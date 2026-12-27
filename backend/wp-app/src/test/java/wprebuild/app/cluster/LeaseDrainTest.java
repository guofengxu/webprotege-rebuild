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
 * Two clustered contexts: drain releases leases immediately (P10-02).
 *
 * <p>GateGuard facts: Surefire {@code LeaseDrainTest} via tasks/P10/P10-02-lease-lifecycle-drain.md
 * lines 40 and 62; Glob found no LeaseDrainTest; Testcontainers PostgreSQL and temp wp.data-dir
 * only; user asked {@code 完成 P10-02}.
 */
@Testcontainers
class LeaseDrainTest {

    private static final String ADMIN = "admin";
    private static final String ADMIN_PASSWORD = "admin-password";
    private static final String THING = "http://www.w3.org/2002/07/owl#Thing";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @Test
    @Timeout(value = 3, unit = TimeUnit.MINUTES)
    void closing_the_owner_expires_leases_so_the_standby_can_acquire_immediately() throws Exception {
        Path dataA = Files.createTempDirectory("wp-drain-a-");
        Path dataB = Files.createTempDirectory("wp-drain-b-");
        Node a = start("a", dataA, false);
        Node b = start("b", dataB, false);
        try {
            String token = token(a);
            RestClient restA = rest(a.port, token);
            RestClient restB = rest(b.port, token);
            String first = createProject(restA, "one");
            String second = createProject(restA, "two");
            createEntity(restA, first, "SeedOne");
            createEntity(restA, second, "SeedTwo");
            long epochOne = epoch(first);
            long epochTwo = epoch(second);
            String instanceId = a.context.getBean(ClusterInstanceId.class).value();
            assertThat(epochOne).isEqualTo(1);
            assertThat(epochTwo).isEqualTo(1);

            a.context.close();
            a = null;

            assertThat(expired(first)).isTrue();
            assertThat(expired(second)).isTrue();
            assertThat(epoch(first)).isEqualTo(epochOne);
            assertThat(epoch(second)).isEqualTo(epochTwo);
            assertThat(instanceRow(instanceId)).isZero();

            Exchange taken = createEntityOnce(restB, first, "Takeover");
            assertThat(taken.status()).as(taken.body()).isBetween(200, 299);
            assertThat(epoch(first)).isEqualTo(epochOne + 1);
            Exchange takenTwo = createEntityOnce(restB, second, "TakeoverTwo");
            assertThat(takenTwo.status()).as(takenTwo.body()).isBetween(200, 299);
            assertThat(epoch(second)).isEqualTo(epochTwo + 1);
        } finally {
            closeQuietly(b);
            closeQuietly(a);
        }
    }

    @Test
    @Timeout(value = 3, unit = TimeUnit.MINUTES)
    void in_flight_write_commits_and_new_writes_after_drain_starts_are_503() throws Exception {
        Path dataA = Files.createTempDirectory("wp-drain-write-a-");
        Path dataB = Files.createTempDirectory("wp-drain-write-b-");
        Node a = start("a", dataA, false, Duration.ofSeconds(1));
        Node b = start("b", dataB, false, Duration.ofMillis(50));
        try {
            String token = token(a);
            RestClient restA = rest(a.port, token);
            String projectId = createProject(restA, "held");
            createEntity(restA, projectId, "Existing");
            CountDownLatch pause = new CountDownLatch(1);
            CountDownLatch arrived = new CountDownLatch(1);
            a.fence.pauseBeforeCheck(pause, arrived);
            AtomicInteger inFlight = new AtomicInteger(-1);
            Thread writer = Thread.ofVirtual().name("wp-drain-in-flight").start(() -> {
                Exchange exchange = createEntityOnce(restA, projectId, "InFlight");
                inFlight.set(exchange.status());
            });
            assertThat(arrived.await(15, TimeUnit.SECONDS)).isTrue();
            DrainState drain = a.context.getBean(DrainState.class);
            Thread closing = Thread.ofVirtual().name("wp-drain-close").start(a.context::close);
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < deadline && !drain.draining()) {
                Thread.sleep(20);
            }
            assertThat(drain.draining()).isTrue();
            pause.countDown();
            Exchange late = exchange(
                    rest(a.port, token),
                    HttpMethod.POST,
                    "/api/projects",
                    Map.of("name", "too-late", "description", "drain"));
            writer.join(TimeUnit.SECONDS.toMillis(30));
            closing.join(TimeUnit.SECONDS.toMillis(60));
            a = null;
            assertThat(inFlight.get()).isBetween(200, 299);
            assertThat(late.status()).as(late.body()).isEqualTo(503);
        } finally {
            closeQuietly(b);
            closeQuietly(a);
        }
    }

    @Test
    @Timeout(value = 3, unit = TimeUnit.MINUTES)
    void drain_completes_when_marking_draining_fails() throws Exception {
        Path dataA = Files.createTempDirectory("wp-drain-fail-a-");
        Path dataB = Files.createTempDirectory("wp-drain-fail-b-");
        Node a = start("a", dataA, true, Duration.ofMillis(50));
        Node b = start("b", dataB, false, Duration.ofMillis(50));
        try {
            String token = token(a);
            RestClient restA = rest(a.port, token);
            RestClient restB = rest(b.port, token);
            String projectId = createProject(restA, "mark-fail");
            createEntity(restA, projectId, "Seed");
            long epoch = epoch(projectId);
            String instanceId = a.context.getBean(ClusterInstanceId.class).value();

            a.context.close();
            a = null;

            assertThat(expired(projectId)).isTrue();
            assertThat(epoch(projectId)).isEqualTo(epoch);
            assertThat(instanceRow(instanceId)).isZero();
            Exchange taken = createEntityOnce(restB, projectId, "AfterFailedMark");
            assertThat(taken.status()).as(taken.body()).isBetween(200, 299);
            assertThat(epoch(projectId)).isEqualTo(epoch + 1);
        } finally {
            closeQuietly(b);
            closeQuietly(a);
        }
    }

    private static Node start(String name, Path dataDir, boolean failMarkDraining) {
        return start(name, dataDir, failMarkDraining, Duration.ofMillis(50));
    }

    private static Node start(String name, Path dataDir, boolean failMarkDraining, Duration drainDelay) {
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
                        "--wp.cluster.drain-delay=" + drainDelay.toMillis() + "ms",
                        "--wp.bootstrap.admin.username=" + ADMIN,
                        "--wp.bootstrap.admin.password=" + ADMIN_PASSWORD,
                        "--wp.bootstrap.admin.email=admin@example.com",
                        "--server.shutdown=graceful",
                        "--spring.lifecycle.timeout-per-shutdown-phase=30s",
                        "--spring.main.banner-mode=off");
        if (failMarkDraining) {
            context.getBean(JdbcProjectLeases.class).failMarkDraining(true);
        }
        return new Node(name, port, context, (LeaseAppendFence) context.getBean(AppendFence.class));
    }

    private static String token(Node node) {
        RestClient rest = rest(node.port);
        Exchange exchange = exchange(
                rest,
                HttpMethod.POST,
                "/api/auth/tokens",
                Map.of("username", ADMIN, "password", ADMIN_PASSWORD, "deviceName", "drain"));
        assertThat(exchange.status()).isEqualTo(200);
        return JSON.readTree(exchange.body()).path("accessToken").asString();
    }

    private static String createProject(RestClient rest, String name) {
        Exchange exchange =
                exchange(rest, HttpMethod.POST, "/api/projects", Map.of("name", name, "description", "drain"));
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

    private static int instanceRow(String instanceId) {
        Integer count = jdbc().queryForObject(
                        "select count(*) from cluster_instances where instance_id = ?", Integer.class, instanceId);
        return count == null ? 0 : count;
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

    private record Node(String name, int port, ConfigurableApplicationContext context, LeaseAppendFence fence) {}

    private record Exchange(int status, String body) {}
}
