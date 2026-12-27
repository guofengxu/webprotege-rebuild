package wprebuild.app.cluster;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import wprebuild.kernel.id.ProjectId;

/**
 * Streams one hop to the project holder with JDK {@link HttpClient} (ADR-017 §2).
 *
 * <p>GateGuard facts: {@code ProjectRoutingFilter} calls {@link #forward}; OwnerForwarderTest;
 * ClusterConfig; tasks/P10/P10-03-project-request-forwarding.md lines 31–38; Glob found no
 * OwnerForwarder; no data files; user asked {@code 完成 P10-03}.
 */
public final class OwnerForwarder implements AutoCloseable, DisposableBean {

    public static final String HOP_HEADER = "X-WP-Cluster-Hop";

    public static final String OWNER_UNAVAILABLE = "PROJECT_OWNER_UNAVAILABLE";

    public static final String OWNER_RESULT_UNKNOWN = "PROJECT_OWNER_RESULT_UNKNOWN";

    private static final Logger log = LoggerFactory.getLogger(OwnerForwarder.class);

    private static final Set<String> HOP = Set.of(
            "connection",
            "keep-alive",
            "proxy-authenticate",
            "proxy-authorization",
            "te",
            "trailers",
            "transfer-encoding",
            "upgrade",
            "host",
            "content-length");

    private static final byte[] UNAVAILABLE_BODY = problem(503, "Service Unavailable", OWNER_UNAVAILABLE);

    private static final byte[] UNKNOWN_BODY = problem(502, "Bad Gateway", OWNER_RESULT_UNKNOWN);

    private final ClusterProperties properties;
    private final String instanceId;
    private final ClusterMeters meters;
    private final ExecutorService executor;
    private final HttpClient client;

    public OwnerForwarder(ClusterProperties properties, String instanceId, ClusterMeters meters) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.instanceId = Objects.requireNonNull(instanceId, "instance id");
        this.meters = Objects.requireNonNull(meters, "meters");
        if (instanceId.isBlank()) {
            throw new IllegalArgumentException("instance id must not be blank");
        }
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .executor(executor)
                .connectTimeout(properties.forwardConnectTimeout())
                .build();
    }

    public void forward(
            HttpServletRequest request,
            HttpServletResponse response,
            ClusterDirectory.Holder holder,
            ProjectId projectId)
            throws IOException {
        forward(request, response, holder, projectId, body(request));
    }

    public void forward(
            HttpServletRequest request,
            HttpServletResponse response,
            ClusterDirectory.Holder holder,
            ProjectId projectId,
            byte[] body)
            throws IOException {
        Objects.requireNonNull(body, "body");
        forward(request, response, holder, projectId, HttpRequest.BodyPublishers.ofByteArray(body));
    }

    private void forward(
            HttpServletRequest request,
            HttpServletResponse response,
            ClusterDirectory.Holder holder,
            ProjectId projectId,
            HttpRequest.BodyPublisher publisher)
            throws IOException {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(response, "response");
        Objects.requireNonNull(holder, "holder");
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(publisher, "publisher");
        long started = System.nanoTime();
        meters.forwardBegin();
        boolean timed = false;
        try {
            URI uri;
            try {
                uri = target(request, holder);
            } catch (IllegalArgumentException invalid) {
                meters.forward("unavailable", started);
                timed = true;
                log.warn("forward of project {} to {} rejected invalid holder address", projectId, holder.instanceId());
                writeUnavailable(response, holder);
                return;
            }
            boolean streamingWait = streamingRequest(request);
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri).method(request.getMethod(), publisher);
            copyRequestHeaders(request, builder);
            builder.header(HOP_HEADER, instanceId);
            Duration headerWait = streamingWait ? properties.streamIdleTimeout() : properties.forwardResponseTimeout();
            if (!streamingWait) {
                builder.timeout(headerWait);
            }
            CompletableFuture<HttpResponse<InputStream>> future =
                    client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            HttpResponse<InputStream> upstream;
            try {
                upstream = future.get(headerWait.toNanos(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException timeout) {
                meters.forward(streamingWait ? "idle_timeout" : "unknown", started);
                timed = true;
                abandon(future);
                log.warn("forward of project {} to {} timed out waiting for headers", projectId, holder.instanceId());
                writeUnknown(response);
                return;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                meters.forward("unknown", started);
                timed = true;
                abandon(future);
                log.warn("forward of project {} to {} interrupted before headers", projectId, holder.instanceId());
                writeUnknown(response);
                return;
            } catch (ExecutionException failed) {
                boolean unavailable = notSent(failed.getCause());
                meters.forward(unavailable ? "unavailable" : "unknown", started);
                timed = true;
                abandon(future);
                log.warn(
                        "forward of project {} to {} {}",
                        projectId,
                        holder.instanceId(),
                        unavailable ? "unavailable" : "unknown",
                        failed.getCause());
                if (unavailable) {
                    writeUnavailable(response, holder);
                } else {
                    writeUnknown(response);
                }
                return;
            }
            boolean streaming = streamingRequest(request) || eventStream(upstream);
            if (streaming) {
                meters.forward("ok", started);
                timed = true;
            }
            long[] forwarded = {0};
            try {
                copyStatusAndHeaders(upstream, response);
                response.flushBuffer();
                copyBody(upstream.body(), response.getOutputStream(), streaming, forwarded);
                if (!timed) {
                    meters.forward("ok", started);
                    timed = true;
                }
            } catch (StreamIdleTimeoutException idle) {
                cancel(future, upstream);
                if (!timed) {
                    meters.forward("idle_timeout", started);
                    timed = true;
                }
                log.warn(
                        "forward idle timeout for project {} holder {} after {} bytes",
                        projectId,
                        holder.instanceId(),
                        forwarded[0]);
                throw idle;
            } catch (IOException failure) {
                cancel(future, upstream);
                if (!timed) {
                    meters.forward("aborted", started);
                    timed = true;
                }
                if (clientAborted(failure)) {
                    log.debug(
                            "forward of project {} to {} aborted by client after {} bytes",
                            projectId,
                            holder.instanceId(),
                            forwarded[0]);
                } else {
                    log.warn(
                            "forward of project {} to {} failed after {} bytes",
                            projectId,
                            holder.instanceId(),
                            forwarded[0],
                            failure);
                }
                throw failure;
            } finally {
                closeQuietly(upstream);
            }
        } finally {
            if (!timed) {
                meters.forward("aborted", started);
            }
            meters.forwardEnd();
        }
    }

    private void copyBody(InputStream in, OutputStream out, boolean idleWatch, long[] forwarded) throws IOException {
        byte[] buffer = new byte[8192];
        while (true) {
            int read = read(in, buffer, idleWatch);
            if (read < 0) {
                return;
            }
            out.write(buffer, 0, read);
            out.flush();
            forwarded[0] += read;
        }
    }

    private int read(InputStream in, byte[] buffer, boolean idleWatch) throws IOException {
        if (!idleWatch) {
            return in.read(buffer);
        }
        Future<Integer> read = executor.submit(() -> in.read(buffer));
        try {
            return read.get(properties.streamIdleTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            read.cancel(true);
            closeQuietly(in);
            throw new StreamIdleTimeoutException();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            read.cancel(true);
            throw new IOException("interrupted while copying forwarded stream", interrupted);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            throw new IOException(cause);
        }
    }

    private static void copyStatusAndHeaders(HttpResponse<InputStream> upstream, HttpServletResponse response) {
        response.setStatus(upstream.statusCode());
        Set<String> hop =
                hopHeaders(upstream.headers().firstValue(HttpHeaders.CONNECTION).orElse(null));
        for (String name : upstream.headers().map().keySet()) {
            if (hop(name, hop)) {
                continue;
            }
            for (String value : upstream.headers().allValues(name)) {
                response.addHeader(name, value);
            }
        }
    }

    private static void copyRequestHeaders(HttpServletRequest request, HttpRequest.Builder builder) {
        Set<String> hop = hopHeaders(request.getHeader(HttpHeaders.CONNECTION));
        Enumeration<String> names = request.getHeaderNames();
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            if (hop(name, hop) || HOP_HEADER.equalsIgnoreCase(name) || forwarded(name)) {
                continue;
            }
            Enumeration<String> values = request.getHeaders(name);
            while (values.hasMoreElements()) {
                try {
                    builder.header(name, values.nextElement());
                } catch (IllegalArgumentException restricted) {
                    // JDK forbids setting hop-by-hop headers on HttpRequest
                }
            }
        }
        copyOrFill(request, builder, "X-Forwarded-For", request.getRemoteAddr());
        copyOrFill(request, builder, "X-Forwarded-Proto", request.isSecure() ? "https" : "http");
        String host = request.getHeader(HttpHeaders.HOST);
        if (host == null || host.isBlank()) {
            host = request.getServerName();
        }
        copyOrFill(request, builder, "X-Forwarded-Host", host);
    }

    private static void copyOrFill(
            HttpServletRequest request, HttpRequest.Builder builder, String name, String fallback) {
        Enumeration<String> values = request.getHeaders(name);
        if (values != null && values.hasMoreElements()) {
            while (values.hasMoreElements()) {
                builder.header(name, values.nextElement());
            }
            return;
        }
        if (fallback != null && !fallback.isBlank()) {
            builder.header(name, fallback);
        }
    }

    private static boolean forwarded(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.equals("x-forwarded-for") || lower.equals("x-forwarded-proto") || lower.equals("x-forwarded-host");
    }

    private static Set<String> hopHeaders(String connection) {
        Set<String> hop = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        hop.addAll(HOP);
        if (connection == null || connection.isBlank()) {
            return hop;
        }
        for (String token : connection.split(",")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) {
                hop.add(trimmed);
            }
        }
        return hop;
    }

    private static boolean hop(String name, Set<String> hop) {
        if (name.regionMatches(true, 0, "Proxy-", 0, 6)) {
            return true;
        }
        return hop.contains(name);
    }

    private static URI target(HttpServletRequest request, ClusterDirectory.Holder holder) {
        String base = holder.address();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String path = request.getRequestURI();
        String query = request.getQueryString();
        String spec = base + path + (query == null || query.isEmpty() ? "" : "?" + query);
        return URI.create(spec);
    }

    private static HttpRequest.BodyPublisher body(HttpServletRequest request) {
        if (!hasBody(request)) {
            return HttpRequest.BodyPublishers.noBody();
        }
        return HttpRequest.BodyPublishers.ofInputStream(() -> {
            try {
                return request.getInputStream();
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        });
    }

    private static boolean hasBody(HttpServletRequest request) {
        long length = request.getContentLengthLong();
        if (length > 0) {
            return true;
        }
        String encoding = request.getHeader(HttpHeaders.TRANSFER_ENCODING);
        if (encoding != null && !encoding.isBlank()) {
            return true;
        }
        String method = request.getMethod();
        return "POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method);
    }

    private static boolean streamingRequest(HttpServletRequest request) {
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        if (accept != null && accept.toLowerCase(Locale.ROOT).contains("text/event-stream")) {
            return true;
        }
        String uri = request.getRequestURI();
        return uri != null && (uri.endsWith("/events") || uri.contains("/events/poll"));
    }

    private static boolean eventStream(HttpResponse<InputStream> upstream) {
        return upstream.headers()
                .firstValue(HttpHeaders.CONTENT_TYPE)
                .orElse("")
                .toLowerCase(Locale.ROOT)
                .contains("text/event-stream");
    }

    private static boolean clientAborted(IOException failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            String name = current.getClass().getName();
            if (name.endsWith("ClientAbortException")) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && (message.contains("Broken pipe") || message.contains("Connection reset by peer"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean notSent(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof ConnectException
                    || current instanceof HttpConnectTimeoutException
                    || current instanceof NoRouteToHostException
                    || current instanceof UnresolvedAddressException
                    || current instanceof UnknownHostException
                    || current instanceof SSLException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static void writeUnavailable(HttpServletResponse response, ClusterDirectory.Holder holder)
            throws IOException {
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(holder.retryAfterSeconds()));
        write(response, 503, UNAVAILABLE_BODY);
    }

    private static void writeUnknown(HttpServletResponse response) throws IOException {
        write(response, 502, UNKNOWN_BODY);
    }

    private static void write(HttpServletResponse response, int status, byte[] body) throws IOException {
        if (response.isCommitted()) {
            response.getOutputStream().close();
            return;
        }
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getOutputStream().write(body);
    }

    private static byte[] problem(int status, String title, String code) {
        String json = "{\"type\":\"about:blank\",\"title\":\""
                + title
                + "\",\"status\":"
                + status
                + ",\"code\":\""
                + code
                + "\"}";
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private static void cancel(CompletableFuture<?> future, HttpResponse<InputStream> upstream) {
        future.cancel(true);
        closeQuietly(upstream);
    }

    private static void abandon(CompletableFuture<HttpResponse<InputStream>> future) {
        future.cancel(true);
        future.whenComplete((response, error) -> closeQuietly(response));
    }

    private static void closeQuietly(HttpResponse<InputStream> upstream) {
        if (upstream == null) {
            return;
        }
        closeQuietly(upstream.body());
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        try {
            in.close();
        } catch (IOException ignored) {
            // already closed
        }
    }

    @Override
    public void close() {
        try {
            client.shutdownNow();
            client.awaitTermination(Duration.ofSeconds(2));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            executor.shutdownNow();
        }
    }

    @Override
    public void destroy() {
        close();
    }

    static final class StreamIdleTimeoutException extends IOException {
        StreamIdleTimeoutException() {
            super("forwarded stream idle timeout");
        }
    }
}
