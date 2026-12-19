package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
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
 * FULL API keys cannot call proposal mutation endpoints (P8-04).
 *
 * <p>GateGuard facts: called by Surefire ProposalApiKeyGuardTest via tasks/P8/P8-04-proposal-lifecycle.md
 * line 68; Glob found none; no data files; user asked 完成任务卡 P8-04-proposal-lifecycle.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@TestPropertySource(
        properties = {
            "wp.data-dir=${java.io.tmpdir}/webprotege-rebuild-p8-04-key-guard",
            "wp.bootstrap.admin.username=admin",
            "wp.bootstrap.admin.password=admin-password",
            "wp.bootstrap.admin.email=admin@example.com",
            "wp.cors.allowed-origins=http://127.0.0.1:5173",
            "server.shutdown=immediate"
        })
class ProposalApiKeyGuardTest {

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
    void full_key_is_forbidden_on_every_unsafe_proposal_endpoint() throws Exception {
        Api admin = session();
        admin.login("admin", ADMIN_PASSWORD);
        String projectId = createProject(admin, "P8-04-guard");
        String viewerId = createUser(admin, "viewer");
        String editorId = createUser(admin, "editor");
        admin.json(
                HttpMethod.PUT, "/api/projects/" + projectId + "/members/" + viewerId, 200, Map.of("role", "CAN_VIEW"));
        admin.json(
                HttpMethod.PUT, "/api/projects/" + projectId + "/members/" + editorId, 200, Map.of("role", "CAN_EDIT"));
        Api viewer = session();
        viewer.login(viewerId, "user-password");
        Api editor = session();
        editor.login(editorId, "user-password");
        String proposeKey = issueApiKey(viewer, "viewer-propose", "PROPOSE");
        String fullKey = issueApiKey(editor, "editor-full", "FULL");
        UUID proposalId = propose(proposeKey, projectId);
        String prefix = "/api/projects/" + projectId + "/proposals/" + proposalId;
        assertForbidden(raw(HttpMethod.POST, prefix + "/approve", fullKey, Map.of("expectedHead", 0)));
        assertForbidden(raw(HttpMethod.POST, prefix + "/reject", fullKey, null));
        assertForbidden(raw(HttpMethod.POST, prefix + "/withdraw", fullKey, null));
        assertForbidden(raw(HttpMethod.POST, prefix + "/resolve", fullKey, Map.of("outcome", "ABANDONED")));
    }

    private void assertForbidden(HttpExchange response) {
        assertThat(response.status()).isEqualTo(403);
        assertThat(json.readTree(response.body()).path("code").asString()).isEqualTo("API_KEY_NOT_ALLOWED");
    }

    private UUID propose(String apiKey, String projectId) throws Exception {
        try (McpSyncClient client = mcpClient(apiKey)) {
            client.initialize();
            CallToolResult result = client.callTool(CallToolRequest.builder("propose_create_entities")
                    .arguments(Map.of(
                            "projectId",
                            projectId,
                            "entityType",
                            "CLASS",
                            "names",
                            List.of("Guarded"),
                            "parents",
                            List.of(THING)))
                    .build());
            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            TextContent text = (TextContent) result.content().getFirst();
            return UUID.fromString(
                    json.readTree(text.text()).path("result").path("proposalId").asString());
        }
    }

    private HttpExchange raw(HttpMethod method, String path, String apiKey, Object body) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(30));
        RestClient client =
                RestClient.builder().baseUrl(baseUrl()).requestFactory(factory).build();
        RestClient.RequestBodySpec spec =
                client.method(method).uri(path).header(ApiKeyAuthenticationFilter.HEADER, apiKey);
        if (body != null) {
            spec.contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(body));
        }
        return spec.exchange((request, response) -> {
            byte[] bytes = response.getBody().readAllBytes();
            return new HttpExchange(response.getStatusCode().value(), new String(bytes, StandardCharsets.UTF_8));
        });
    }

    private String createProject(Api api, String name) {
        return api.json(HttpMethod.POST, "/api/projects", 201, Map.of("name", name, "description", "p8-04"))
                .path("projectId")
                .asString();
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

    private String issueApiKey(Api api, String name, String scope) {
        return api.json(HttpMethod.POST, "/api/me/api-keys", 201, Map.of("name", name, "scope", scope))
                .path("apiKey")
                .asString();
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
                    : ProposalApiKeyGuardTest.this.json.writeValueAsString(body);
            HttpExchange response = exchange(method, path, contentType, payload);
            assertThat(response.status()).as(response.body()).isEqualTo(status);
            if (response.body() == null || response.body().isBlank()) {
                return ProposalApiKeyGuardTest.this.json.missingNode();
            }
            return ProposalApiKeyGuardTest.this.json.readTree(response.body());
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

    private record HttpExchange(int status, String body) {}
}
