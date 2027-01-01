package wprebuild.app.events;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.WpApplication;
import wprebuild.app.cluster.ClusterListener;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.app.web.security.DeletedAccountFilter;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Deleting a user on a non-holder closes the holder's SSE and marks the cache (P10-07).
 *
 * <p>GateGuard facts: Surefire {@code RoleChangeFanOutTest} via
 * tasks/P10/P10-07-events-cluster-relay.md lines 41 and 62; Glob found no RoleChangeFanOutTest;
 * Testcontainers PostgreSQL and temp {@code wp.data-dir} only; user asked {@code 请继续执行}.
 */
@Testcontainers
class RoleChangeFanOutTest {

    private static final String ADMIN = "admin";
    private static final String ADMIN_PASSWORD = "admin-password";
    private static final String USER_PASSWORD = "user-password-12";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @Test
    @Timeout(value = 4, unit = TimeUnit.MINUTES)
    void deleting_a_user_on_a_non_holder_closes_holder_sse_without_loading_the_project() throws Exception {
        Path dataA = Files.createTempDirectory("wp-p10-07-a-");
        Path dataB = Files.createTempDirectory("wp-p10-07-b-");
        Node a = start("a", dataA);
        Node b = start("b", dataB);
        try {
            waitUntil(
                    () -> a.context.getBean(ClusterListener.class).connected()
                            && b.context.getBean(ClusterListener.class).connected(),
                    Duration.ofSeconds(10));
            RestClient restA = rest(a.port, token(a, ADMIN, ADMIN_PASSWORD, "fanout-admin"));
            RestClient restB = rest(b.port, token(b, ADMIN, ADMIN_PASSWORD, "fanout-admin-b"));

            String userId = "u-" + UUID.randomUUID().toString().substring(0, 8);
            Exchange createdUser = exchange(
                    restA,
                    HttpMethod.POST,
                    "/api/admin/users",
                    Map.of(
                            "userId",
                            userId,
                            "displayName",
                            userId,
                            "email",
                            userId + "@example.com",
                            "initialPassword",
                            USER_PASSWORD));
            assertThat(createdUser.status()).as(createdUser.body()).isEqualTo(201);

            String projectId = createProject(restA, "held");
            Exchange granted = exchange(
                    restA,
                    HttpMethod.PUT,
                    "/api/projects/" + projectId + "/members/" + userId,
                    Map.of("role", "CAN_VIEW"));
            assertThat(granted.status()).as(granted.body()).isEqualTo(200);

            String userToken = token(a, userId, USER_PASSWORD, "fanout-u");
            double loadedOnB = loaded(b);
            try (SseStream sse = sse(a.port, projectId, userToken)) {
                waitUntil(
                        () -> a.context
                                .getBean(ProjectEventHub.class)
                                .subscribers(ProjectId.of(projectId))
                                .contains(new UserId(userId)),
                        Duration.ofSeconds(5));

                Exchange deleted = exchange(restB, HttpMethod.DELETE, "/api/admin/users/" + userId, null);
                assertThat(deleted.status()).as(deleted.body()).isEqualTo(204);

                sse.awaitClose(Duration.ofSeconds(2));
            }

            assertThat(loaded(b)).isEqualTo(loadedOnB);
            assertThat(b.context.getBean(ProjectRuntimeRegistry.class).peek(ProjectId.of(projectId)))
                    .isEmpty();
            waitUntil(
                    () -> a.context.getBean(DeletedAccountFilter.class).isMarkedDeleted(new UserId(userId)),
                    Duration.ofSeconds(2));
        } finally {
            closeQuietly(b);
            closeQuietly(a);
        }
    }

    private static Node start(String name, Path dataDir) {
        int port = freePort();
        ConfigurableApplicationContext context = new SpringApplicationBuilder(WpApplication.class, SharedMeters.class)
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

    private static String token(Node node, String username, String password, String device) {
        Exchange exchange = exchange(
                rest(node.port),
                HttpMethod.POST,
                "/api/auth/tokens",
                Map.of("username", username, "password", password, "deviceName", device));
        assertThat(exchange.status()).as(exchange.body()).isEqualTo(200);
        return JSON.readTree(exchange.body()).path("accessToken").asString();
    }

    private static String createProject(RestClient rest, String name) {
        Exchange exchange =
                exchange(rest, HttpMethod.POST, "/api/projects", Map.of("name", name, "description", "fanout"));
        assertThat(exchange.status()).as(exchange.body()).isEqualTo(201);
        return JSON.readTree(exchange.body()).path("projectId").asString();
    }

    private static double loaded(Node node) {
        return node.context
                .getBean(MeterRegistry.class)
                .get("wp.runtime.loaded")
                .gauge()
                .value();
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

    private static SseStream sse(int port, String projectId, String token) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/projects/" + projectId + "/events"))
                .timeout(Duration.ofSeconds(30))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .GET()
                .build();
        HttpResponse<InputStream> response =
                HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            String body = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
            response.body().close();
            throw new AssertionError("sse status " + response.statusCode() + " " + body);
        }
        return new SseStream(response.body());
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException("no free port", ex);
        }
    }

    private static void waitUntil(BooleanSupplier condition, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("timed out after " + timeout);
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

    @Configuration
    static class SharedMeters {

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    private record Node(String name, int port, ConfigurableApplicationContext context) {}

    private record Exchange(int status, String body) {}

    private static final class SseStream implements AutoCloseable {

        private final InputStream input;
        private final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        private final Thread reader;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean eof = new AtomicBoolean();

        private SseStream(InputStream input) {
            this.input = input;
            this.reader = Thread.ofVirtual().start(this::read);
        }

        private void awaitClose(Duration timeout) throws InterruptedException {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!eof.get() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(eof.get()).isTrue();
        }

        private void read() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    frames.add(line);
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
