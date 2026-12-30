package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import wprebuild.app.revision.AppendFence;

/**
 * Drain makes readiness 503 before leases are released; in-flight commands finish (P10-10).
 *
 * <p>GateGuard facts: Surefire {@code GracefulShutdownTest} via
 * tasks/P10/P10-10-actuator-health-drain.md lines 37 and 54; Glob found none; Testcontainers
 * PostgreSQL and temp wp.data-dir only; user asked {@code 完成 P10-10-actuator-health-drain}.
 */
@Testcontainers
class GracefulShutdownTest {

    private static final String ADMIN = "admin";
    private static final String ADMIN_PASSWORD = "admin-password";
    private static final String THING = "http://www.w3.org/2002/07/owl#Thing";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @Test
    @Timeout(value = 3, unit = TimeUnit.MINUTES)
    void closing_refuses_readiness_then_releases_leases_while_in_flight_command_completes() throws Exception {
        Path dataDir = Files.createTempDirectory("wp-graceful-");
        Node node = start(dataDir);
        try {
            String token = token(node);
            RestClient rest = rest(node.port, token);
            String projectId = createProject(rest, "held");
            createEntity(rest, projectId, "Existing");
            long epoch = epoch(projectId);

            CountDownLatch pause = new CountDownLatch(1);
            CountDownLatch arrived = new CountDownLatch(1);
            node.fence.pauseBeforeCheck(pause, arrived);
            AtomicInteger inFlight = new AtomicInteger(-1);
            Thread writer = Thread.ofVirtual().name("wp-graceful-in-flight").start(() -> {
                Exchange exchange = createEntityOnce(rest, projectId, "InFlight");
                inFlight.set(exchange.status());
            });
            assertThat(arrived.await(15, TimeUnit.SECONDS)).isTrue();

            DrainState drain = node.context.getBean(DrainState.class);
            Thread closing = Thread.ofVirtual().name("wp-graceful-close").start(node.context::close);
            long drainDeadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < drainDeadline && !drain.draining()) {
                Thread.sleep(20);
            }
            assertThat(drain.draining()).isTrue();

            int readiness = waitForReadiness(node.port, 503, Duration.ofSeconds(5));
            assertThat(readiness).isEqualTo(503);
            assertThat(expired(projectId)).isFalse();
            assertThat(epoch(projectId)).isEqualTo(epoch);

            pause.countDown();
            writer.join(TimeUnit.SECONDS.toMillis(30));
            closing.join(TimeUnit.SECONDS.toMillis(60));
            node = null;

            assertThat(inFlight.get()).isBetween(200, 299);
            assertThat(expired(projectId)).isTrue();
            assertThat(epoch(projectId)).isEqualTo(epoch);
        } finally {
            closeQuietly(node);
        }
    }

    private static Node start(Path dataDir) {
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
                        "--wp.cluster.drain-delay=2s",
                        "--wp.bootstrap.admin.username=" + ADMIN,
                        "--wp.bootstrap.admin.password=" + ADMIN_PASSWORD,
                        "--wp.bootstrap.admin.email=admin@example.com",
                        "--server.shutdown=graceful",
                        "--spring.lifecycle.timeout-per-shutdown-phase=30s",
                        "--spring.main.banner-mode=off");
        return new Node(port, context, (LeaseAppendFence) context.getBean(AppendFence.class));
    }

    private static int waitForReadiness(int port, int expected, Duration timeout) {
        RestClient probe = rest(port);
        long deadline = System.nanoTime() + timeout.toNanos();
        int last = -1;
        while (System.nanoTime() < deadline) {
            last = readiness(probe);
            if (last == expected) {
                return last;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return last;
            }
        }
        return last;
    }

    private static int readiness(RestClient probe) {
        try {
            return probe.get()
                    .uri("/actuator/health/readiness")
                    .exchange((request, response) -> response.getStatusCode().value());
        } catch (RuntimeException ignored) {
            return -1;
        }
    }

    private static String token(Node node) {
        RestClient rest = rest(node.port);
        Exchange exchange = exchange(
                rest,
                HttpMethod.POST,
                "/api/auth/tokens",
                Map.of("username", ADMIN, "password", ADMIN_PASSWORD, "deviceName", "graceful"));
        assertThat(exchange.status()).isEqualTo(200);
        return JSON.readTree(exchange.body()).path("accessToken").asString();
    }

    private static String createProject(RestClient rest, String name) {
        Exchange exchange =
                exchange(rest, HttpMethod.POST, "/api/projects", Map.of("name", name, "description", "graceful"));
        assertThat(exchange.status()).as(exchange.body()).isEqualTo(201);
        return JSON.readTree(exchange.body()).path("projectId").asString();
    }

    private static void createEntity(RestClient rest, String projectId, String name) {
        Exchange exchange = createEntityOnce(rest, projectId, name);
        assertThat(exchange.status()).as(exchange.body()).isBetween(200, 299);
    }

    private static Exchange createEntityOnce(RestClient rest, String projectId, String name) {
        try {
            return exchange(
                    rest,
                    HttpMethod.POST,
                    "/api/projects/" + projectId + "/entities",
                    Map.of("entityType", "CLASS", "names", List.of(name), "parents", List.of(THING)));
        } catch (RuntimeException failure) {
            return new Exchange(0, failure.toString());
        }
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
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(30));
        return RestClient.builder()
                .baseUrl("http://127.0.0.1:" + port)
                .requestFactory(factory)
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

    private static boolean expired(String projectId) {
        Boolean value = jdbc().queryForObject(
                        "select expires_at <= now() from project_leases where project_id = ?",
                        Boolean.class,
                        UUID.fromString(projectId));
        return Boolean.TRUE.equals(value);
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

    private record Node(int port, ConfigurableApplicationContext context, LeaseAppendFence fence) {}

    private record Exchange(int status, String body) {}
}
