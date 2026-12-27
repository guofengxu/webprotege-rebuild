package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.WpApplication;
import wprebuild.kernel.id.ProjectId;

/**
 * SSE and long-poll from a non-owner are streamed through to the holder (P10-03).
 *
 * <p>GateGuard facts: Surefire {@code ForwardedEventsTest} via
 * tasks/P10/P10-03-project-request-forwarding.md lines 43 and 63; Glob found no ForwardedEventsTest;
 * Testcontainers PostgreSQL, temp {@code wp.data-dir}, and access tokens only; user asked
 * {@code 完成 P10-03}.
 */
@Testcontainers
class ForwardedEventsTest {

    private static final String ADMIN = "admin";
    private static final String ADMIN_PASSWORD = "admin-password";
    private static final String THING = "http://www.w3.org/2002/07/owl#Thing";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @Test
    @Timeout(value = 4, unit = TimeUnit.MINUTES)
    void forwarded_sse_and_long_poll_see_holder_events_and_unauthenticated_requests_do_not_take_leases()
            throws Exception {
        Path dataA = Files.createTempDirectory("wp-fwd-a-");
        Path dataB = Files.createTempDirectory("wp-fwd-b-");
        Node a = start("a", dataA);
        Node b = start("b", dataB);
        try {
            String token = token(a);
            RestClient restA = rest(a.port, token);
            String projectId = createProject(restA, "held");
            createEntity(restA, projectId, "Seed");
            assertThat(holderInstance(projectId))
                    .isEqualTo(a.context.getBean(ClusterInstanceId.class).value());

            try (SseStream sse = sse(b.port, projectId, token, null)) {
                createEntity(restA, projectId, "FromA");
                SseFrame frame = sse.awaitContaining(Duration.ofSeconds(5), "FromA");
                assertThat(frame.event()).isNotEqualTo("resync");
            }

            long after = head(b.port, projectId, token);
            Thread poller = null;
            try {
                HttpClient pollClient = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(5))
                        .build();
                var pollResult = new java.util.concurrent.CompletableFuture<HttpResponse<String>>();
                poller = Thread.ofVirtual().name("wp-fwd-poll").start(() -> {
                    try {
                        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                                        + b.port
                                        + "/api/projects/"
                                        + projectId
                                        + "/events/poll?after="
                                        + after
                                        + "&timeout=25"))
                                .timeout(Duration.ofSeconds(30))
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                .GET()
                                .build();
                        pollResult.complete(pollClient.send(request, HttpResponse.BodyHandlers.ofString()));
                    } catch (Exception failure) {
                        pollResult.completeExceptionally(failure);
                    }
                });
                Thread.sleep(400);
                createEntity(restA, projectId, "PollFromA");
                HttpResponse<String> poll = pollResult.get(5, TimeUnit.SECONDS);
                assertThat(poll.statusCode()).isEqualTo(200);
                assertThat(poll.body()).contains("PollFromA");
            } finally {
                if (poller != null) {
                    poller.join(2_000);
                }
            }

            long epoch = epoch(projectId);
            String holder = holderInstance(projectId);
            Instant expires = expiresAt(projectId);
            HttpResponse<String> unauthenticated = HttpClient.newHttpClient()
                    .send(
                            HttpRequest.newBuilder(
                                            URI.create("http://127.0.0.1:" + b.port + "/api/projects/" + projectId))
                                    .timeout(Duration.ofSeconds(10))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(unauthenticated.statusCode()).isEqualTo(401);
            assertThat(epoch(projectId)).isEqualTo(epoch);
            assertThat(holderInstance(projectId)).isEqualTo(holder);
            assertThat(expiresAt(projectId)).isEqualTo(expires);
            assertThat(b.context.getBean(ProjectOwnership.class).heldEpoch(ProjectId.of(projectId)))
                    .isEmpty();

            try (SseStream live = sse(b.port, projectId, token, null)) {
                a.context.publishEvent(
                        new ProjectOwnershipLost(ProjectId.of(projectId), ProjectOwnershipLost.Reason.DRAIN));
                live.awaitClose(Duration.ofSeconds(5));
            }
            try (SseStream again = sse(b.port, projectId, token, "1")) {
                SseFrame resync = again.awaitNamed(Duration.ofSeconds(2));
                assertThat(resync.event()).isEqualTo("resync");
            }
        } finally {
            closeQuietly(b);
            closeQuietly(a);
        }
    }

    private static Node start(String name, Path dataDir) {
        int port = freePort();
        ConfigurableApplicationContext context = new SpringApplicationBuilder(WpApplication.class)
                .run(
                        "--server.port=" + port,
                        "--spring.datasource.url=" + postgres.getJdbcUrl(),
                        "--spring.datasource.username=" + postgres.getUsername(),
                        "--spring.datasource.password=" + postgres.getPassword(),
                        "--wp.data-dir=" + dataDir.toAbsolutePath(),
                        "--wp.cluster.enabled=true",
                        "--wp.cluster.advertised-url=http://127.0.0.1:" + port,
                        "--wp.cluster.lease-ttl=30s",
                        "--wp.cluster.renew-interval=10s",
                        "--wp.cluster.fence-margin=5s",
                        "--wp.bootstrap.admin.username=" + ADMIN,
                        "--wp.bootstrap.admin.password=" + ADMIN_PASSWORD,
                        "--wp.bootstrap.admin.email=admin@example.com",
                        "--server.shutdown=graceful",
                        "--spring.main.banner-mode=off");
        return new Node(name, port, context);
    }

    private static String token(Node node) {
        Exchange exchange = exchange(
                rest(node.port),
                HttpMethod.POST,
                "/api/auth/tokens",
                Map.of("username", ADMIN, "password", ADMIN_PASSWORD, "deviceName", "fwd"));
        assertThat(exchange.status()).isEqualTo(200);
        return JSON.readTree(exchange.body()).path("accessToken").asString();
    }

    private static String createProject(RestClient rest, String name) {
        Exchange exchange =
                exchange(rest, HttpMethod.POST, "/api/projects", Map.of("name", name, "description", "fwd"));
        assertThat(exchange.status()).as(exchange.body()).isEqualTo(201);
        return JSON.readTree(exchange.body()).path("projectId").asString();
    }

    private static void createEntity(RestClient rest, String projectId, String name) {
        Exchange exchange = exchange(
                rest,
                HttpMethod.POST,
                "/api/projects/" + projectId + "/entities",
                Map.of("entityType", "CLASS", "names", List.of(name), "parents", List.of(THING)));
        assertThat(exchange.status()).as(exchange.body()).isBetween(200, 299);
    }

    private static RestClient rest(int port) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(30));
        return RestClient.builder()
                .baseUrl("http://127.0.0.1:" + port)
                .requestFactory(factory)
                .build();
    }

    private static RestClient rest(int port, String token) {
        return rest(port)
                .mutate()
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
    }

    private static Exchange exchange(RestClient rest, HttpMethod method, String path, Object body) {
        var spec = rest.method(method).uri(path);
        if (body != null) {
            spec.contentType(MediaType.APPLICATION_JSON).body(JSON.writeValueAsString(body));
        }
        return spec.exchange((request, response) -> {
            String text = new String(response.getBody().readAllBytes());
            return new Exchange(response.getStatusCode().value(), text);
        });
    }

    private static long head(int port, String projectId, String token) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(
                        "http://127.0.0.1:" + port + "/api/projects/" + projectId + "/events/poll?after=0&timeout=0"))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .GET()
                .build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        long head = 0;
        for (var node : JSON.readTree(response.body())) {
            head = Math.max(head, node.path("revNo").asLong());
        }
        return head;
    }

    private static SseStream sse(int port, String projectId, String token, String lastEventId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/projects/" + projectId + "/events"))
                .timeout(Duration.ofSeconds(30))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .GET();
        if (lastEventId != null) {
            builder.header("Last-Event-ID", lastEventId);
        }
        HttpResponse<InputStream> response =
                HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            String body = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
            response.body().close();
            throw new AssertionError("sse status " + response.statusCode() + " " + body);
        }
        return new SseStream(response.body());
    }

    private static JdbcTemplate jdbc() {
        return new JdbcTemplate(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    private static long epoch(String projectId) {
        Long value = jdbc().queryForObject(
                        "select epoch from project_leases where project_id = ?",
                        Long.class,
                        UUID.fromString(projectId));
        assertThat(value).isNotNull();
        return value;
    }

    private static String holderInstance(String projectId) {
        return jdbc().queryForObject(
                        "select instance_id from project_leases where project_id = ?",
                        String.class,
                        UUID.fromString(projectId));
    }

    private static Instant expiresAt(String projectId) {
        return jdbc().queryForObject(
                        "select expires_at from project_leases where project_id = ?",
                        Instant.class,
                        UUID.fromString(projectId));
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException("no free port", ex);
        }
    }

    private static void closeQuietly(Node node) {
        if (node == null || node.context == null) {
            return;
        }
        try {
            node.context.close();
        } catch (RuntimeException ignored) {
            // already closing
        }
    }

    private record Node(String name, int port, ConfigurableApplicationContext context) {}

    private record Exchange(int status, String body) {}

    private record SseFrame(String id, String event, String data) {}

    private static final class SseStream implements AutoCloseable {

        private final InputStream input;
        private final BlockingQueue<SseFrame> frames = new LinkedBlockingQueue<>();
        private final Thread reader;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean eof = new AtomicBoolean();

        private SseStream(InputStream input) {
            this.input = input;
            this.reader = Thread.ofVirtual().start(this::read);
        }

        private SseFrame awaitNamed(Duration timeout) throws InterruptedException {
            return awaitContaining(timeout, null);
        }

        private SseFrame awaitContaining(Duration timeout, String text) throws InterruptedException {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (true) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    throw new AssertionError("no matching SSE frame");
                }
                SseFrame frame = frames.poll(left, TimeUnit.NANOSECONDS);
                assertThat(frame).isNotNull();
                if (frame.event() == null) {
                    continue;
                }
                if (text == null || frame.data().contains(text)) {
                    return frame;
                }
            }
        }

        private void awaitClose(Duration timeout) throws InterruptedException {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!eof.get() && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            assertThat(eof.get()).isTrue();
        }

        private void read() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                String id = null;
                String event = null;
                StringBuilder data = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (event != null || !data.isEmpty()) {
                            frames.add(new SseFrame(id, event, data.toString()));
                        }
                        id = null;
                        event = null;
                        data.setLength(0);
                        continue;
                    }
                    if (line.startsWith(":")) {
                        continue;
                    }
                    int colon = line.indexOf(':');
                    if (colon < 0) {
                        continue;
                    }
                    String field = line.substring(0, colon);
                    String value = line.substring(colon + 1);
                    if (value.startsWith(" ")) {
                        value = value.substring(1);
                    }
                    switch (field) {
                        case "id" -> id = value;
                        case "event" -> event = value;
                        case "data" -> {
                            if (!data.isEmpty()) {
                                data.append('\n');
                            }
                            data.append(value);
                        }
                        default -> {
                            // ignore retry / unknown
                        }
                    }
                }
            } catch (IOException ex) {
                // closed by the test or the owner
            } finally {
                eof.set(true);
            }
        }

        @Override
        public void close() throws InterruptedException {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                input.close();
            } catch (IOException ex) {
                // closing unblocks the reader
            }
            reader.join(2_000);
        }
    }
}
