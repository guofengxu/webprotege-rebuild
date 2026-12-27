package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.WpApplication;
import wprebuild.app.search.SearchEntities;
import wprebuild.app.web.security.ApiKeyAuthenticationFilter;
import wprebuild.kernel.id.ProjectId;

/**
 * MCP {@code tools/call} on a non-owner is forwarded to the holder (P10-04).
 *
 * <p>GateGuard facts: Surefire {@code ForwardedMcpTest} via
 * tasks/P10/P10-04-mcp-request-routing.md lines 41 and 59; Glob found no ForwardedMcpTest;
 * Testcontainers PostgreSQL, temp {@code wp.data-dir}, and API keys; user asked
 * {@code 完成任务卡 P10-04}.
 */
@Testcontainers
class ForwardedMcpTest {

    private static final String ADMIN = "admin";
    private static final String ADMIN_PASSWORD = "admin-password";
    private static final String THING = "http://www.w3.org/2002/07/owl#Thing";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @Test
    @Timeout(value = 4, unit = TimeUnit.MINUTES)
    void search_on_non_owner_matches_holder_and_only_holder_counts_the_command() throws Exception {
        Path dataA = Files.createTempDirectory("wp-mcp-a-");
        Path dataB = Files.createTempDirectory("wp-mcp-b-");
        Node a = start("a", dataA);
        Node b = start("b", dataB);
        try {
            String token = token(a);
            RestClient restA = rest(a.port, token);
            String projectId = createProject(restA, "mcp-held");
            createEntity(restA, projectId, "Seed");
            assertThat(holderInstance(projectId))
                    .isEqualTo(a.context.getBean(ClusterInstanceId.class).value());
            assertThat(b.context.getBean(ProjectOwnership.class).heldEpoch(ProjectId.of(projectId)))
                    .isEmpty();
            String apiKey = issueApiKey(restA);

            long beforeA = commandCount(a);
            long beforeB = commandCount(b);
            JsonNode fromNonOwner = searchEntities(b.port, apiKey, projectId, "Seed");
            JsonNode fromOwner = searchEntities(a.port, apiKey, projectId, "Seed");

            assertThat(fromNonOwner).isEqualTo(fromOwner);
            assertThat(displayNames(fromNonOwner)).anyMatch(name -> name.contains("Seed"));
            assertThat(commandCount(a)).isGreaterThan(beforeA);
            assertThat(commandCount(b)).isEqualTo(beforeB);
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

    private static String token(Node node) {
        Exchange exchange = exchange(
                rest(node.port),
                HttpMethod.POST,
                "/api/auth/tokens",
                Map.of("username", ADMIN, "password", ADMIN_PASSWORD, "deviceName", "mcp-fwd"));
        assertThat(exchange.status()).isEqualTo(200);
        return JSON.readTree(exchange.body()).path("accessToken").asString();
    }

    private static String createProject(RestClient rest, String name) {
        Exchange exchange =
                exchange(rest, HttpMethod.POST, "/api/projects", Map.of("name", name, "description", "mcp"));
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

    private static String issueApiKey(RestClient rest) {
        Exchange exchange = exchange(rest, HttpMethod.POST, "/api/me/api-keys", Map.of("name", "mcp-fwd"));
        assertThat(exchange.status()).as(exchange.body()).isEqualTo(201);
        String key = JSON.readTree(exchange.body()).path("apiKey").asString();
        assertThat(key).isNotBlank();
        return key;
    }

    private static JsonNode searchEntities(int port, String apiKey, String projectId, String query) throws Exception {
        String payload =
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"search_entities\","
                        + "\"arguments\":{\"projectId\":\""
                        + projectId
                        + "\",\"query\":\""
                        + query
                        + "\",\"limit\":20}}}";
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                .timeout(Duration.ofSeconds(30))
                .header(HttpHeaders.ACCEPT, "application/json, text/event-stream")
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(ApiKeyAuthenticationFilter.HEADER, apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        JsonNode rpc = jsonRpc(response.body());
        assertThat(rpc.path("result").path("isError").asBoolean()).isFalse();
        String text = rpc.path("result").path("content").path(0).path("text").asString();
        assertThat(text).isNotBlank();
        JsonNode body = JSON.readTree(text);
        assertThat(body.path("truncated").asBoolean()).isFalse();
        return body.path("result");
    }

    private static JsonNode jsonRpc(String body) {
        String json = body;
        int data = body.indexOf("data:");
        if (data >= 0) {
            int end = body.indexOf('\n', data);
            json = (end < 0 ? body.substring(data + 5) : body.substring(data + 5, end)).strip();
        }
        return JSON.readTree(json);
    }

    private static List<String> displayNames(JsonNode nodes) {
        ArrayList<String> values = new ArrayList<>();
        if (nodes != null && nodes.isArray()) {
            nodes.forEach(node -> values.add(node.path("displayName").asString()));
        }
        return values;
    }

    private static long commandCount(Node node) {
        Timer timer = node.context
                .getBean(MeterRegistry.class)
                .find("wp.command")
                .tag("command", SearchEntities.class.getName())
                .timer();
        return timer == null ? 0 : timer.count();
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
            String text = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
            return new Exchange(response.getStatusCode().value(), text);
        });
    }

    private static String holderInstance(String projectId) {
        return new JdbcTemplate(new DriverManagerDataSource(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()))
                .queryForObject(
                        "select instance_id from project_leases where project_id = ?",
                        String.class,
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

    @Configuration
    static class SharedMeters {

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    private record Node(String name, int port, ConfigurableApplicationContext context) {}

    private record Exchange(int status, String body) {}
}
