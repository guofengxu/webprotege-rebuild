package wprebuild.app.projection;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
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
import wprebuild.app.cluster.ClusterInstanceId;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.kernel.id.ProjectId;

/**
 * Projection outbox on a non-owner uses a detached runtime and does not take the lease (P10-08).
 *
 * <p>GateGuard facts: Surefire {@code ProjectionConsumerOnNonOwnerTest} via
 * tasks/P10/P10-08-background-consumers-detached-runtime.md lines 34 and 53; Glob found no
 * ProjectionConsumerOnNonOwnerTest; Testcontainers PostgreSQL and temp wp.data-dir only; user asked
 * {@code 完成 P10-08}.
 */
@Testcontainers
class ProjectionConsumerOnNonOwnerTest {

    private static final String ADMIN = "admin";
    private static final String ADMIN_PASSWORD = "admin-password";
    private static final String THING = "http://www.w3.org/2002/07/owl#Thing";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @Test
    @Timeout(value = 4, unit = TimeUnit.MINUTES)
    void non_owner_projects_without_taking_the_lease() throws Exception {
        Path dataA = Files.createTempDirectory("wp-proj-a-");
        Path dataB = Files.createTempDirectory("wp-proj-b-");
        Node a = start("a", dataA, false);
        Node b = start("b", dataB, true);
        try {
            String token = token(a);
            RestClient restA = rest(a.port, token);
            String projectId = createProject(restA, "held");
            createEntity(restA, projectId, "Seed");
            String owner = a.context.getBean(ClusterInstanceId.class).value();
            assertThat(holderInstance(projectId)).isEqualTo(owner);
            long head = head(projectId);
            assertThat(head).isPositive();

            awaitUntil(() -> projectionRev(projectId) == head, 30);
            assertThat(projectionRev(projectId)).isEqualTo(head);
            assertThat(holderInstance(projectId)).isEqualTo(owner);
            assertThat(b.context.getBean(ProjectRuntimeRegistry.class).peek(ProjectId.of(projectId)))
                    .isEmpty();
            assertThat(leaseInstance(
                            projectId,
                            b.context.getBean(ClusterInstanceId.class).value()))
                    .isZero();
        } finally {
            closeQuietly(b);
            closeQuietly(a);
        }
    }

    private static Node start(String name, Path dataDir, boolean projectionConsumer) {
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
                        "--wp.projection.enabled=" + projectionConsumer,
                        "--wp.outbox.enabled=" + projectionConsumer,
                        "--wp.outbox.poll-interval=100ms",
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
                Map.of("username", ADMIN, "password", ADMIN_PASSWORD, "deviceName", "proj"));
        assertThat(exchange.status()).isEqualTo(200);
        return JSON.readTree(exchange.body()).path("accessToken").asString();
    }

    private static String createProject(RestClient rest, String name) {
        Exchange exchange =
                exchange(rest, HttpMethod.POST, "/api/projects", Map.of("name", name, "description", "proj"));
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

    private static RestClient rest(int port, String token) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(30));
        RestClient.Builder builder =
                RestClient.builder().baseUrl("http://127.0.0.1:" + port).requestFactory(factory);
        if (token != null) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return builder.build();
    }

    private static RestClient rest(int port) {
        return rest(port, null);
    }

    private static Exchange exchange(RestClient rest, HttpMethod method, String path, Object body) {
        var spec = rest.method(method).uri(path);
        if (body != null) {
            spec.contentType(MediaType.APPLICATION_JSON).body(JSON.writeValueAsString(body));
        }
        var response = spec.retrieve().toEntity(String.class);
        return new Exchange(response.getStatusCode().value(), response.getBody());
    }

    private static long head(String projectId) {
        Long value = jdbc().queryForObject(
                        "select coalesce(max(rev_no), 0) from revisions where project_id = ?",
                        Long.class,
                        UUID.fromString(projectId));
        assertThat(value).isNotNull();
        return value;
    }

    private static long projectionRev(String projectId) {
        List<Long> values = jdbc().query(
                        "select rev_no from projection.project_state where project_id = ?",
                        (rs, rowNum) -> rs.getLong("rev_no"),
                        UUID.fromString(projectId));
        return values.isEmpty() ? -1L : values.getFirst();
    }

    private static String holderInstance(String projectId) {
        return jdbc().queryForObject(
                        "select instance_id from project_leases where project_id = ?",
                        String.class,
                        UUID.fromString(projectId));
    }

    private static int leaseInstance(String projectId, String instanceId) {
        Integer count = jdbc().queryForObject(
                        "select count(*) from project_leases where project_id = ? and instance_id = ?",
                        Integer.class,
                        UUID.fromString(projectId),
                        instanceId);
        assertThat(count).isNotNull();
        return count;
    }

    private static JdbcTemplate jdbc() {
        return new JdbcTemplate(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    private static void awaitUntil(BooleanSupplier condition, int seconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        assertThat(condition.getAsBoolean())
                .as("condition not met within %s s", seconds)
                .isTrue();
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
}
