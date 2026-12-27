package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.kernel.id.ProjectId;

/**
 * JDK HttpClient forwards methods, headers, and bodies without buffering the request (P10-03).
 *
 * <p>GateGuard facts: Surefire {@code OwnerForwarderTest} via
 * tasks/P10/P10-03-project-request-forwarding.md lines 42 and 63; Glob found no OwnerForwarderTest;
 * in-process {@code com.sun.net.httpserver.HttpServer} only; 50 MB body is generated on the fly;
 * user asked {@code 完成 P10-03}.
 */
class OwnerForwarderTest {

    private static final ProjectId PROJECT = ProjectId.of("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    private static final long FIFTY_MB = 50L * 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private HttpServer server;
    private OwnerForwarder forwarder;
    private ClusterMeters meters;
    private Captured captured;

    @BeforeEach
    void start() throws IOException {
        captured = new Captured();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::echo);
        server.setExecutor(Runnable::run);
        server.start();
        meters = new ClusterMeters(new SimpleMeterRegistry());
        forwarder = new OwnerForwarder(
                properties(Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(1)), "forwarder-1", meters);
    }

    @AfterEach
    void stop() {
        if (forwarder != null) {
            forwarder.close();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void get_put_post_and_delete_copy_status_headers_and_body() throws Exception {
        assertEcho("GET", null);
        assertEcho("PUT", "put-body");
        assertEcho("POST", "post-body");
        assertEcho("DELETE", null);
    }

    @Test
    void fifty_megabyte_upload_is_streamed_without_buffering_the_whole_body() throws Exception {
        AtomicLong requestBytesWhenOwnerSawFirst = new AtomicLong(-1);
        AtomicLong requestBytesRead = new AtomicLong();
        CountDownLatch ownerSawFirst = new CountDownLatch(1);
        server.removeContext("/");
        server.createContext("/", exchange -> {
            try (InputStream in = exchange.getRequestBody()) {
                int first = in.read();
                requestBytesWhenOwnerSawFirst.set(requestBytesRead.get());
                ownerSawFirst.countDown();
                if (first >= 0) {
                    in.skipNBytes(FIFTY_MB - 1);
                }
                byte[] ok = "streamed".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, ok.length);
                exchange.getResponseBody().write(ok);
            } finally {
                exchange.close();
            }
        });
        StreamingRequest request =
                new StreamingRequest("POST", "/api/projects/" + PROJECT + "/ontologies", FIFTY_MB, requestBytesRead);
        request.setContentType("multipart/form-data; boundary=----wp");
        MockHttpServletResponse response = new MockHttpServletResponse();

        forwarder.forward(request, response, holder(), PROJECT);

        assertThat(ownerSawFirst.await(15, TimeUnit.SECONDS)).isTrue();
        assertThat(requestBytesWhenOwnerSawFirst.get())
                .as("owner saw the first byte before the servlet stream was fully consumed")
                .isLessThan(1024 * 1024);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).isEqualTo("streamed");
    }

    @Test
    void hop_by_hop_headers_are_stripped_and_cluster_hop_and_set_cookie_are_kept() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/projects/" + PROJECT + "/entities");
        request.addHeader(HttpHeaders.CONNECTION, "keep-alive");
        request.addHeader("Keep-Alive", "timeout=5");
        request.addHeader("TE", "trailers");
        request.addHeader(HttpHeaders.HOST, "client.example");
        request.addHeader(HttpHeaders.COOKIE, "sid=abc");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer token");
        request.addHeader("X-API-Key", "key-1");
        request.addHeader("X-XSRF-TOKEN", "csrf");
        request.addHeader("Last-Event-ID", "12");
        request.addHeader("X-Custom", "keep");
        MockHttpServletResponse response = new MockHttpServletResponse();

        forwarder.forward(request, response, holder(), PROJECT);

        assertThat(captured.header("connection")).isNull();
        assertThat(captured.header("keep-alive")).isNull();
        assertThat(captured.header("te")).isNull();
        assertThat(captured.header("host"))
                .isEqualTo("127.0.0.1:" + server.getAddress().getPort());
        assertThat(captured.header(OwnerForwarder.HOP_HEADER.toLowerCase(Locale.ROOT)))
                .isEqualTo("forwarder-1");
        assertThat(captured.header("cookie")).isEqualTo("sid=abc");
        assertThat(captured.header("authorization")).isEqualTo("Bearer token");
        assertThat(captured.header("x-api-key")).isEqualTo("key-1");
        assertThat(captured.header("x-xsrf-token")).isEqualTo("csrf");
        assertThat(captured.header("last-event-id")).isEqualTo("12");
        assertThat(captured.header("x-custom")).isEqualTo("keep");
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).contains("sid=xyz; Path=/");
        assertThat(response.getHeader(HttpHeaders.CONNECTION)).isNull();
    }

    @Test
    void connection_refused_is_503_with_retry_after() throws Exception {
        int closed = freePort();
        MockHttpServletResponse response = new MockHttpServletResponse();

        forwarder.forward(
                request("GET", "/api/projects/" + PROJECT),
                response,
                new ClusterDirectory.Holder("gone", "http://127.0.0.1:" + closed, Duration.ofSeconds(7)),
                PROJECT);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("7");
        assertThat(JSON.readTree(response.getContentAsByteArray()).path("code").asString())
                .isEqualTo(OwnerForwarder.OWNER_UNAVAILABLE);
    }

    @Test
    void owner_reads_body_then_closes_is_502_unknown() throws Exception {
        server.removeContext("/");
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.close();
        });
        MockHttpServletRequest request = request("POST", "/api/projects/" + PROJECT + "/entities");
        request.setContent("payload".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();

        forwarder.forward(request, response, holder(), PROJECT);

        assertThat(response.getStatus()).isEqualTo(502);
        assertThat(response.getHeader(HttpHeaders.RETRY_AFTER)).isNull();
        assertThat(JSON.readTree(response.getContentAsByteArray()).path("code").asString())
                .isEqualTo(OwnerForwarder.OWNER_RESULT_UNKNOWN);
    }

    @Test
    void owner_exceeding_response_timeout_is_502() throws Exception {
        forwarder.close();
        forwarder = new OwnerForwarder(
                properties(Duration.ofSeconds(2), Duration.ofMillis(400), Duration.ofSeconds(2)),
                "forwarder-1",
                meters);
        server.removeContext("/");
        server.createContext("/", exchange -> {
            try {
                Thread.sleep(2_000);
                exchange.sendResponseHeaders(200, 0);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        MockHttpServletResponse response = new MockHttpServletResponse();

        forwarder.forward(request("GET", "/api/projects/" + PROJECT), response, holder(), PROJECT);

        assertThat(response.getStatus()).isEqualTo(502);
        assertThat(JSON.readTree(response.getContentAsByteArray()).path("code").asString())
                .isEqualTo(OwnerForwarder.OWNER_RESULT_UNKNOWN);
    }

    @Test
    void owner_disconnect_after_partial_body_aborts_the_client() throws Exception {
        byte[] half = "abcdefghij".getBytes(StandardCharsets.UTF_8);
        server.removeContext("/");
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, 40);
            exchange.getResponseBody().write(half);
            exchange.getResponseBody().flush();
            exchange.close();
        });
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() ->
                        forwarder.forward(request("GET", "/api/projects/" + PROJECT), response, holder(), PROJECT))
                .isInstanceOf(IOException.class);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsByteArray().length).isGreaterThan(0);
        assertThat(response.getContentAsByteArray().length).isLessThan(40);
    }

    @Test
    void streaming_header_idle_timeout_is_502() throws Exception {
        forwarder.close();
        forwarder = new OwnerForwarder(
                properties(Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofMillis(400)),
                "forwarder-1",
                meters);
        server.removeContext("/");
        server.createContext("/", exchange -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        MockHttpServletRequest request = request("GET", "/api/projects/" + PROJECT + "/events");
        request.addHeader(HttpHeaders.ACCEPT, "text/event-stream");
        MockHttpServletResponse response = new MockHttpServletResponse();
        long started = System.nanoTime();

        forwarder.forward(request, response, holder(), PROJECT);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
        assertThat(response.getStatus()).isEqualTo(502);
        assertThat(JSON.readTree(response.getContentAsByteArray()).path("code").asString())
                .isEqualTo(OwnerForwarder.OWNER_RESULT_UNKNOWN);
    }

    @Test
    void sse_idle_timeout_interrupts_the_copy() throws Exception {
        forwarder.close();
        forwarder = new OwnerForwarder(
                properties(Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofMillis(400)),
                "forwarder-1",
                meters);
        server.removeContext("/");
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(": hi\n\n".getBytes(StandardCharsets.UTF_8));
            exchange.getResponseBody().flush();
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        MockHttpServletRequest request = request("GET", "/api/projects/" + PROJECT + "/events");
        request.addHeader(HttpHeaders.ACCEPT, "text/event-stream");
        MockHttpServletResponse response = new MockHttpServletResponse();
        long started = System.nanoTime();

        assertThatThrownBy(() -> forwarder.forward(request, response, holder(), PROJECT))
                .isInstanceOf(IOException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
        assertThat(response.getContentAsString()).contains(": hi");
    }

    private void echo(HttpExchange exchange) throws IOException {
        captured.method = exchange.getRequestMethod();
        captured.path = exchange.getRequestURI().toString();
        captured.headers.clear();
        exchange.getRequestHeaders()
                .forEach((name, values) -> captured.headers.put(name.toLowerCase(Locale.ROOT), values));
        byte[] body = exchange.getRequestBody().readAllBytes();
        captured.body = new String(body, StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add(HttpHeaders.SET_COOKIE, "sid=xyz; Path=/");
        exchange.getResponseHeaders().add(HttpHeaders.CONNECTION, "close");
        exchange.getResponseHeaders().add("X-Echo-Method", captured.method);
        byte[] out = ("echo:" + captured.method + ":" + captured.body).getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(201, out.length);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(out);
        }
    }

    private void assertEcho(String method, String body) throws Exception {
        MockHttpServletRequest request = request(method, "/api/projects/" + PROJECT + "/item?x=1");
        if (body != null) {
            request.setContent(body.getBytes(StandardCharsets.UTF_8));
            request.setContentType("text/plain");
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        forwarder.forward(request, response, holder(), PROJECT);
        assertThat(response.getStatus()).isEqualTo(201);
        assertThat(response.getHeader("X-Echo-Method")).isEqualTo(method);
        assertThat(response.getContentAsString()).isEqualTo("echo:" + method + ":" + (body == null ? "" : body));
        assertThat(captured.path).isEqualTo("/api/projects/" + PROJECT + "/item?x=1");
        assertThat(captured.method).isEqualTo(method);
    }

    private ClusterDirectory.Holder holder() {
        return new ClusterDirectory.Holder(
                "owner-a", "http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(11));
    }

    private static MockHttpServletRequest request(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        int query = uri.indexOf('?');
        if (query >= 0) {
            request.setRequestURI(uri.substring(0, query));
            request.setQueryString(uri.substring(query + 1));
        }
        request.setRemoteAddr("203.0.113.9");
        request.setScheme("http");
        request.setServerName("client.example");
        return request;
    }

    private static ClusterProperties properties(Duration connect, Duration responseTimeout, Duration idle) {
        return new ClusterProperties(
                true,
                "http://127.0.0.1:9",
                Duration.ofSeconds(30),
                Duration.ofSeconds(10),
                Duration.ofSeconds(5),
                Duration.ofSeconds(5),
                connect,
                responseTimeout,
                idle);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        }
    }

    private static final class Captured {
        private String method;
        private String path;
        private String body;
        private final Map<String, List<String>> headers = new java.util.LinkedHashMap<>();

        private String header(String name) {
            List<String> values = headers.get(name);
            return values == null || values.isEmpty() ? null : values.getFirst();
        }
    }

    /**
     * Generates {@code size} bytes on demand. The 50 MB assertion compares {@code read} with the
     * owner's first-byte time so the forwarder cannot have slurped the whole body first.
     */
    private static final class StreamingRequest extends MockHttpServletRequest {

        private final GeneratingServletInputStream stream;

        private StreamingRequest(String method, String uri, long size, AtomicLong read) {
            super(method, uri);
            this.stream = new GeneratingServletInputStream(size, read);
            this.size = size;
            addHeader(HttpHeaders.CONTENT_LENGTH, Long.toString(size));
            setRemoteAddr("203.0.113.9");
        }

        private final long size;

        @Override
        public int getContentLength() {
            return (int) size;
        }

        @Override
        public long getContentLengthLong() {
            return size;
        }

        @Override
        public ServletInputStream getInputStream() {
            return stream;
        }
    }

    private static final class GeneratingServletInputStream extends ServletInputStream {

        private final long size;
        private final AtomicLong read;
        private long offset;
        private final AtomicBoolean finished = new AtomicBoolean();

        private GeneratingServletInputStream(long size, AtomicLong read) {
            this.size = size;
            this.read = read;
        }

        @Override
        public int read() {
            if (offset >= size) {
                finished.set(true);
                return -1;
            }
            offset++;
            read.set(offset);
            return 'x';
        }

        @Override
        public int read(byte[] buffer, int off, int len) {
            if (offset >= size) {
                finished.set(true);
                return -1;
            }
            int n = (int) Math.min(len, size - offset);
            for (int i = 0; i < n; i++) {
                buffer[off + i] = 'x';
            }
            offset += n;
            read.set(offset);
            if (offset >= size) {
                finished.set(true);
            }
            return n;
        }

        @Override
        public boolean isFinished() {
            return finished.get();
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
            throw new UnsupportedOperationException();
        }
    }
}
