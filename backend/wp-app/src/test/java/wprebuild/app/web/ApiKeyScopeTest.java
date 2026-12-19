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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.support.TestcontainersConfiguration;
import wprebuild.app.web.security.ApiKeyAuthenticationFilter;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@TestPropertySource(
        properties = {
            "wp.data-dir=${java.io.tmpdir}/webprotege-rebuild-p8-02-scope",
            "wp.bootstrap.admin.username=admin",
            "wp.bootstrap.admin.password=admin-password",
            "wp.bootstrap.admin.email=admin@example.com",
            "wp.cors.allowed-origins=http://127.0.0.1:5173",
            "server.shutdown=immediate"
        })
class ApiKeyScopeTest {

    private static final String ADMIN_PASSWORD = "admin-password";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String THING = OWLRDFVocabulary.OWL_THING.getIRI().toString();

    private final JsonMapper json = JsonMapper.builder().build();

    private final List<AutoCloseable> open = new ArrayList<>();

    private final JdbcClient jdbc;

    @LocalServerPort
    private int port;

    ApiKeyScopeTest(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @AfterEach
    void closeClients() throws Exception {
        for (AutoCloseable client : open) {
            client.close();
        }
        open.clear();
    }

    @Test
    void migrated_keys_default_to_full() {
        Api admin = session();
        admin.login("admin", ADMIN_PASSWORD);
        String userId = createUser(admin, "migrated");
        UUID keyId = UUID.randomUUID();
        jdbc.sql("""
                        insert into api_keys (key_id, user_id, name, key_sha256)
                        values (?, ?, 'legacy', decode('00', 'hex') || decode(replace(?, '-', ''), 'hex'))
                        """).param(keyId).param(userId).param(keyId.toString()).update();
        String scope = jdbc.sql("select scope from api_keys where key_id = ?")
                .param(keyId)
                .query(String.class)
                .single();
        assertThat(scope).isEqualTo("FULL");
    }

    @Test
    void create_without_scope_issues_full() {
        Api admin = session();
        admin.login("admin", ADMIN_PASSWORD);
        JsonNode issued = admin.json(HttpMethod.POST, "/api/me/api-keys", 201, Map.of("name", "compat"));
        assertThat(issued.path("scope").asString()).isEqualTo("FULL");
        JsonNode listed = admin.json(HttpMethod.GET, "/api/me/api-keys", 200, null);
        assertThat(listed.get(0).path("scope").asString()).isEqualTo("FULL");
    }

    @Test
    void scopes_allow_get_and_restrict_post() {
        Fixture fx = fixture();
        for (String scope : List.of("READ", "PROPOSE", "FULL")) {
            String key = issueApiKey(fx.editor, scope + "-get", scope);
            HttpExchange me = rawApiKey(HttpMethod.GET, "/api/auth/me", key);
            assertThat(me.status()).as(scope).isEqualTo(200);
        }
        String readKey = issueApiKey(fx.editor, "read-post", "READ");
        String proposeKey = issueApiKey(fx.editor, "propose-post", "PROPOSE");
        String fullKey = issueApiKey(fx.editor, "full-post", "FULL");
        assertScopeDenied(rawApiKey(HttpMethod.POST, "/api/me/api-keys", readKey, Map.of("name", "denied-read")));
        assertScopeDenied(rawApiKey(HttpMethod.POST, "/api/me/api-keys", proposeKey, Map.of("name", "denied-propose")));
        HttpExchange created = rawApiKey(HttpMethod.POST, "/api/me/api-keys", fullKey, Map.of("name", "ok-full"));
        assertThat(created.status()).isEqualTo(201);
        assertThat(json.readTree(created.body()).path("scope").asString()).isEqualTo("FULL");
    }

    @Test
    void api_keys_cannot_approve_regardless_of_scope() {
        Fixture fx = fixture();
        UUID proposalId = UUID.fromString(propose(issueApiKey(fx.viewer, "viewer-propose", "PROPOSE"), fx.projectId)
                .path("result")
                .path("proposalId")
                .asString());
        for (String scope : List.of("READ", "PROPOSE", "FULL")) {
            String key = issueApiKey(fx.editor, "approve-" + scope, scope);
            HttpExchange response = rawApiKey(
                    HttpMethod.POST, "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve", key);
            assertThat(response.status()).as(scope).isEqualTo(403);
            assertThat(json.readTree(response.body()).path("code").asString())
                    .as(scope)
                    .isEqualTo("API_KEY_NOT_ALLOWED");
        }
    }

    @Test
    void session_and_bearer_posts_are_not_scoped() {
        Fixture fx = fixture();
        JsonNode sessionIssued = fx.editor.json(HttpMethod.POST, "/api/me/api-keys", 201, Map.of("name", "session-ok"));
        assertThat(sessionIssued.path("scope").asString()).isEqualTo("FULL");
        JsonNode tokens = anonymous()
                .json(
                        HttpMethod.POST,
                        "/api/auth/tokens",
                        200,
                        Map.of("username", fx.editorId, "password", "user-password", "deviceName", "phone"));
        String access = tokens.path("accessToken").asString();
        HttpExchange bearer = rawBearer(HttpMethod.POST, "/api/me/api-keys", access, Map.of("name", "bearer-ok"));
        assertThat(bearer.status()).isEqualTo(201);
        assertThat(json.readTree(bearer.body()).path("scope").asString()).isEqualTo("FULL");
    }

    @Test
    void read_key_cannot_propose_and_propose_key_records_api_key_id() throws Exception {
        Fixture fx = fixture();
        String readKey = issueApiKey(fx.viewer, "viewer-read", "READ");
        try (McpSyncClient client = mcpClient(readKey)) {
            client.initialize();
            CallToolResult denied = client.callTool(proposeRequest(fx.projectId, List.of("Blocked")));
            assertThat(denied.isError()).isEqualTo(Boolean.TRUE);
            assertThat(readToolJson(denied).path("code").asString()).isEqualTo("API_KEY_SCOPE");
        }
        String proposeKey = issueApiKey(fx.viewer, "viewer-propose", "PROPOSE");
        UUID keyId = listedKeyId(fx.viewer, "viewer-propose");
        JsonNode proposed = propose(proposeKey, fx.projectId);
        UUID proposalId =
                UUID.fromString(proposed.path("result").path("proposalId").asString());
        UUID storedKey = jdbc.sql("select api_key_id from change_proposal where proposal_id = ?")
                .param(proposalId)
                .query(UUID.class)
                .single();
        assertThat(storedKey).isEqualTo(keyId);
    }

    private void assertScopeDenied(HttpExchange response) {
        assertThat(response.status()).isEqualTo(403);
        assertThat(json.readTree(response.body()).path("code").asString()).isEqualTo("API_KEY_SCOPE");
    }

    private JsonNode propose(String apiKey, String projectId) {
        try (McpSyncClient client = mcpClient(apiKey)) {
            client.initialize();
            CallToolResult result = client.callTool(proposeRequest(projectId, List.of("Scoped")));
            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            return readToolJson(result);
        }
    }

    private static CallToolRequest proposeRequest(String projectId, List<String> names) {
        return CallToolRequest.builder("propose_create_entities")
                .arguments(Map.of(
                        "projectId", projectId, "entityType", "CLASS", "names", names, "parents", List.of(THING)))
                .build();
    }

    private UUID listedKeyId(Api api, String name) {
        JsonNode keys = api.json(HttpMethod.GET, "/api/me/api-keys", 200, null);
        for (JsonNode key : keys) {
            if (name.equals(key.path("name").asString())) {
                return UUID.fromString(key.path("keyId").asString());
            }
        }
        throw new AssertionError("key not listed: " + name);
    }

    private Fixture fixture() {
        Api admin = session();
        admin.login("admin", ADMIN_PASSWORD);
        String projectId =
                createProject(admin, "P8-02 " + UUID.randomUUID().toString().substring(0, 8));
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
        return new Fixture(projectId, viewerId, editorId, viewer, editor);
    }

    private String createProject(Api api, String name) {
        JsonNode created =
                api.json(HttpMethod.POST, "/api/projects", 201, Map.of("name", name, "description", "p8-02"));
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

    private String issueApiKey(Api api, String name, String scope) {
        JsonNode issued = api.json(HttpMethod.POST, "/api/me/api-keys", 201, Map.of("name", name, "scope", scope));
        String key = issued.path("apiKey").asString();
        assertThat(key).isNotBlank();
        assertThat(issued.path("scope").asString()).isEqualTo(scope);
        return key;
    }

    private HttpExchange rawApiKey(HttpMethod method, String path, String apiKey) {
        return rawApiKey(method, path, apiKey, null);
    }

    private HttpExchange rawApiKey(HttpMethod method, String path, String apiKey, Object body) {
        return raw(method, path, ApiKeyAuthenticationFilter.HEADER, apiKey, body);
    }

    private HttpExchange rawBearer(HttpMethod method, String path, String accessToken, Object body) {
        return raw(method, path, HttpHeaders.AUTHORIZATION, "Bearer " + accessToken, body);
    }

    private HttpExchange raw(HttpMethod method, String path, String header, String value, Object body) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(30));
        RestClient client =
                RestClient.builder().baseUrl(baseUrl()).requestFactory(factory).build();
        RestClient.RequestBodySpec spec = client.method(method).uri(path).header(header, value);
        if (body != null) {
            spec.contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(body));
        }
        return spec.exchange((request, response) -> {
            byte[] bytes = response.getBody().readAllBytes();
            return new HttpExchange(response.getStatusCode().value(), new String(bytes, StandardCharsets.UTF_8));
        });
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

    private Api anonymous() {
        return session();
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
            Object payload =
                    body == null || body instanceof String ? body : ApiKeyScopeTest.this.json.writeValueAsString(body);
            HttpExchange response = exchange(method, path, contentType, payload);
            assertThat(response.status()).as(response.body()).isEqualTo(status);
            if (response.body() == null || response.body().isBlank()) {
                return ApiKeyScopeTest.this.json.missingNode();
            }
            return ApiKeyScopeTest.this.json.readTree(response.body());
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

    private record Fixture(String projectId, String viewerId, String editorId, Api viewer, Api editor) {}

    private record HttpExchange(int status, String body) {}
}
