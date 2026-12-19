package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.vocab.OWLRDFVocabulary;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.support.TestcontainersConfiguration;
import wprebuild.app.web.security.ApiKeyAuthenticationFilter;

/**
 * MCP read tools for the caller's own-key proposals (P8-05).
 *
 * <p>GateGuard facts: called by Surefire {@code McpProposalReadToolsTest} via
 * tasks/P8/P8-05-proposal-limits.md line 61; Glob found McpProposalPocTest only; tests read
 * change_proposal via MCP; user asked 完成任务卡 P8-05.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@TestPropertySource(
        properties = {
            "wp.data-dir=${java.io.tmpdir}/webprotege-rebuild-p8-05-read",
            "wp.bootstrap.admin.username=admin",
            "wp.bootstrap.admin.password=admin-password",
            "wp.bootstrap.admin.email=admin@example.com",
            "wp.cors.allowed-origins=http://127.0.0.1:5173",
            "server.shutdown=immediate"
        })
class McpProposalReadToolsTest {

    private static final String ADMIN_PASSWORD = "admin-password";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String THING = OWLRDFVocabulary.OWL_THING.getIRI().toString();

    private final JsonMapper json = JsonMapper.builder().build();

    private final List<AutoCloseable> open = new ArrayList<>();

    @LocalServerPort
    private int port;

    @AfterEach
    void closeClients() throws Exception {
        for (AutoCloseable client : open) {
            client.close();
        }
        open.clear();
    }

    @Test
    void key_a_sees_own_proposal_other_keys_do_not() throws Exception {
        Fixture fx = fixture();
        JsonNode proposed = propose(fx.keyA, fx.projectId, List.of("OwnKey"));
        UUID proposalId =
                UUID.fromString(proposed.path("result").path("proposalId").asString());

        try (McpSyncClient clientA = mcpClient(fx.keyA);
                McpSyncClient clientB = mcpClient(fx.keyB);
                McpSyncClient stranger = mcpClient(fx.strangerKey)) {
            clientA.initialize();
            clientB.initialize();
            stranger.initialize();

            JsonNode listed = readToolJson(clientA.callTool(CallToolRequest.builder("list_change_proposals")
                    .arguments(Map.of("projectId", fx.projectId))
                    .build()));
            assertThat(listed.path("result").isArray()).isTrue();
            JsonNode row = listed.path("result").get(0);
            assertThat(row.path("proposalId").asString()).isEqualTo(proposalId.toString());
            assertThat(row.path("tool").asString()).isEqualTo("propose_create_entities");
            assertThat(row.path("summary").asString()).isNotBlank();
            assertThat(row.path("state").asString()).isEqualTo("PENDING");
            assertThat(row.path("arguments").isMissingNode()
                            || row.path("arguments").isNull())
                    .isTrue();
            assertThat(row.path("description").isMissingNode()
                            || row.path("description").isNull())
                    .isTrue();
            assertThat(row.path("createdAt").asString()).isNotBlank();
            assertThat(row.path("expiresAt").asString()).isNotBlank();

            JsonNode got = readToolJson(clientA.callTool(CallToolRequest.builder("get_change_proposal")
                    .arguments(Map.of("projectId", fx.projectId, "proposalId", proposalId.toString()))
                    .build()));
            assertThat(got.path("result").path("proposalId").asString()).isEqualTo(proposalId.toString());
            assertThat(got.path("result").path("state").asString()).isEqualTo("PENDING");
            assertThat(got.path("result").path("arguments").isMissingNode()
                            || got.path("result").path("arguments").isNull())
                    .isTrue();

            JsonNode listedB = readToolJson(clientB.callTool(CallToolRequest.builder("list_change_proposals")
                    .arguments(Map.of("projectId", fx.projectId))
                    .build()));
            assertThat(listedB.path("result").isArray()).isTrue();
            assertThat(listedB.path("result")).isEmpty();

            CallToolResult missingB = clientB.callTool(CallToolRequest.builder("get_change_proposal")
                    .arguments(Map.of("projectId", fx.projectId, "proposalId", proposalId.toString()))
                    .build());
            assertThat(missingB.isError()).isTrue();
            assertThat(readToolJson(missingB).path("code").asString()).isEqualTo("NOT_FOUND");

            CallToolResult listedS = stranger.callTool(CallToolRequest.builder("list_change_proposals")
                    .arguments(Map.of("projectId", fx.projectId))
                    .build());
            if (Boolean.TRUE.equals(listedS.isError())) {
                assertThat(readToolJson(listedS).path("code").asString()).isIn("NOT_FOUND", "PERMISSION_DENIED");
            } else {
                assertThat(readToolJson(listedS).path("result")).isEmpty();
            }

            CallToolResult missingS = stranger.callTool(CallToolRequest.builder("get_change_proposal")
                    .arguments(Map.of("projectId", fx.projectId, "proposalId", proposalId.toString()))
                    .build());
            assertThat(missingS.isError()).isTrue();
            assertThat(readToolJson(missingS).path("code").asString()).isIn("NOT_FOUND", "PERMISSION_DENIED");
        }
    }

    @Test
    void tools_list_includes_read_tools_and_no_decision_tools() throws Exception {
        Fixture fx = fixture();
        try (McpSyncClient client = mcpClient(fx.keyA)) {
            client.initialize();
            List<String> names =
                    client.listTools().tools().stream().map(Tool::name).toList();
            assertThat(names).contains("list_change_proposals", "get_change_proposal", "propose_create_entities");
            assertThat(names)
                    .noneMatch(name -> name.contains("approve")
                            || name.contains("reject")
                            || name.contains("withdraw")
                            || name.contains("resolve"));
        }
    }

    private JsonNode propose(String apiKey, String projectId, List<String> names) throws Exception {
        try (McpSyncClient client = mcpClient(apiKey)) {
            client.initialize();
            CallToolResult result = client.callTool(CallToolRequest.builder("propose_create_entities")
                    .arguments(Map.of(
                            "projectId", projectId, "entityType", "CLASS", "names", names, "parents", List.of(THING)))
                    .build());
            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            return readToolJson(result);
        }
    }

    private Fixture fixture() {
        Api admin = session();
        admin.login("admin", ADMIN_PASSWORD);
        String projectId =
                createProject(admin, "P8-05 " + UUID.randomUUID().toString().substring(0, 8));
        String viewerId = createUser(admin, "viewer");
        String strangerId = createUser(admin, "stranger");
        admin.json(
                HttpMethod.PUT, "/api/projects/" + projectId + "/members/" + viewerId, 200, Map.of("role", "CAN_VIEW"));
        admin.json(
                HttpMethod.PUT,
                "/api/projects/" + projectId + "/members/" + strangerId,
                200,
                Map.of("role", "CAN_VIEW"));
        Api viewer = session();
        viewer.login(viewerId, "user-password");
        Api stranger = session();
        stranger.login(strangerId, "user-password");
        return new Fixture(
                projectId,
                issueApiKey(viewer, "key-a"),
                issueApiKey(viewer, "key-b"),
                issueApiKey(stranger, "stranger-key"));
    }

    private String createProject(Api api, String name) {
        JsonNode created =
                api.json(HttpMethod.POST, "/api/projects", 201, Map.of("name", name, "description", "p8-05"));
        return created.path("projectId").asString();
    }

    private String createUser(Api admin, String prefix) {
        String userId = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
        admin.json(
                HttpMethod.POST,
                "/api/admin/users",
                201,
                Map.of(
                        "userId",
                        userId,
                        "displayName",
                        prefix,
                        "email",
                        userId + "@example.com",
                        "initialPassword",
                        "user-password"));
        return userId;
    }

    private String issueApiKey(Api api, String name) {
        JsonNode issued = api.json(HttpMethod.POST, "/api/me/api-keys", 201, Map.of("name", name, "scope", "PROPOSE"));
        String key = issued.path("apiKey").asString();
        assertThat(key).isNotBlank();
        return key;
    }

    private McpSyncClient mcpClient(String apiKey) {
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(baseUrl())
                .endpoint("/mcp")
                .requestBuilder(HttpRequest.newBuilder().header(ApiKeyAuthenticationFilter.HEADER, apiKey))
                .build();
        McpSyncClient client =
                McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
        open.add(client);
        return client;
    }

    private JsonNode readToolJson(CallToolResult result) {
        assertThat(result.content()).isNotEmpty();
        TextContent text = (TextContent) result.content().getFirst();
        return json.readTree(text.text());
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    private Api session() {
        Api api = new Api();
        open.add(api);
        return api;
    }

    private final class Api implements AutoCloseable {

        private final RestClient client;
        private final Map<String, String> cookies = new LinkedHashMap<>();

        private Api() {
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
            factory.setReadTimeout(Duration.ofSeconds(60));
            this.client = RestClient.builder()
                    .baseUrl(baseUrl())
                    .requestFactory(factory)
                    .requestInterceptor((request, body, execution) -> {
                        if (!cookies.isEmpty()) {
                            request.getHeaders().set(HttpHeaders.COOKIE, cookieHeader());
                        }
                        String csrf = cookies.get("XSRF-TOKEN");
                        if (csrf != null
                                && request.getMethod() != HttpMethod.GET
                                && request.getMethod() != HttpMethod.HEAD) {
                            request.getHeaders().set(CSRF_HEADER, csrf);
                        }
                        return execution.execute(request, body);
                    })
                    .build();
        }

        void login(String username, String password) {
            exchange(HttpMethod.GET, "/api/auth/me", null, null);
            HttpExchange response = exchange(
                    HttpMethod.POST,
                    "/api/auth/login",
                    MediaType.APPLICATION_JSON,
                    Map.of("username", username, "password", password));
            assertThat(response.status()).as(response.body()).isEqualTo(200);
        }

        JsonNode json(HttpMethod method, String path, int status, Object body) {
            MediaType contentType = body == null ? null : MediaType.APPLICATION_JSON;
            Object payload = body == null || body instanceof String
                    ? body
                    : McpProposalReadToolsTest.this.json.writeValueAsString(body);
            HttpExchange response = exchange(method, path, contentType, payload);
            assertThat(response.status()).as(response.body()).isEqualTo(status);
            if (response.body() == null || response.body().isBlank()) {
                return McpProposalReadToolsTest.this.json.missingNode();
            }
            return McpProposalReadToolsTest.this.json.readTree(response.body());
        }

        HttpExchange exchange(HttpMethod method, String path, MediaType contentType, Object body) {
            RestClient.RequestBodySpec spec = client.method(method).uri(path);
            if (contentType != null && body != null) {
                spec.contentType(contentType).body(body);
            }
            return spec.exchange((request, response) -> {
                byte[] bytes = response.getBody().readAllBytes();
                captureCookies(response.getHeaders());
                return new HttpExchange(response.getStatusCode().value(), new String(bytes, StandardCharsets.UTF_8));
            });
        }

        String cookieHeader() {
            return cookies.entrySet().stream()
                    .map(entry -> entry.getKey() + "=" + entry.getValue())
                    .reduce((left, right) -> left + "; " + right)
                    .orElse("");
        }

        private void captureCookies(HttpHeaders headers) {
            List<String> raw = headers.get(HttpHeaders.SET_COOKIE);
            if (raw == null) {
                return;
            }
            for (String header : raw) {
                String pair = header.split(";", 2)[0];
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    cookies.put(
                            pair.substring(0, eq).strip(),
                            pair.substring(eq + 1).strip());
                }
            }
        }

        @Override
        public void close() {}
    }

    private record Fixture(String projectId, String keyA, String keyB, String strangerKey) {}

    private record HttpExchange(int status, String body) {}
}
