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
import wprebuild.app.proposal.ProposalStatus;
import wprebuild.app.support.TestcontainersConfiguration;
import wprebuild.app.web.security.ApiKeyAuthenticationFilter;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@TestPropertySource(
        properties = {
            "wp.data-dir=${java.io.tmpdir}/webprotege-rebuild-p8-02-revoke",
            "wp.bootstrap.admin.username=admin",
            "wp.bootstrap.admin.password=admin-password",
            "wp.bootstrap.admin.email=admin@example.com",
            "wp.cors.allowed-origins=http://127.0.0.1:5173",
            "server.shutdown=immediate"
        })
class ProposalKeyRevocationTest {

    private static final String ADMIN_PASSWORD = "admin-password";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String THING = OWLRDFVocabulary.OWL_THING.getIRI().toString();

    private final JsonMapper json = JsonMapper.builder().build();

    private final List<AutoCloseable> open = new ArrayList<>();

    private final JdbcClient jdbc;

    @LocalServerPort
    private int port;

    ProposalKeyRevocationTest(JdbcClient jdbc) {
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
    void revoking_the_key_rejects_pending_proposal() throws Exception {
        Fixture fx = fixture();
        long headBefore = head(fx.editor, fx.projectId);
        Issued issued = issueProposeKey(fx.viewer, "to-revoke");
        UUID proposalId = propose(issued.plaintext(), fx.projectId, List.of("Revoked"));
        fx.viewer.json(HttpMethod.DELETE, "/api/me/api-keys/" + issued.keyId(), 204, null);
        assertKeyRevoked(fx, proposalId, headBefore);
    }

    @Test
    void deleting_the_proposer_rejects_pending_proposal() throws Exception {
        Fixture fx = fixture();
        long headBefore = head(fx.editor, fx.projectId);
        Issued issued = issueProposeKey(fx.viewer, "user-gone");
        UUID proposalId = propose(issued.plaintext(), fx.projectId, List.of("UserGone"));
        fx.admin.json(HttpMethod.DELETE, "/api/admin/users/" + fx.viewerId, 204, null);
        assertKeyRevoked(fx, proposalId, headBefore);
    }

    @Test
    void approval_succeeds_while_the_key_still_exists() throws Exception {
        Fixture fx = fixture();
        long headBefore = head(fx.editor, fx.projectId);
        Issued issued = issueProposeKey(fx.viewer, "still-valid");
        UUID proposalId = propose(issued.plaintext(), fx.projectId, List.of("Kept"));
        JsonNode approved = fx.editor.json(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                200,
                Map.of("expectedHead", headBefore));
        assertThat(approved.path("status").asString()).isEqualTo("APPLIED");
        assertThat(approved.path("revision").asLong()).isEqualTo(headBefore + 1);
        ChangeProposalRow row = load(proposalId);
        assertThat(row.status()).isEqualTo(ProposalStatus.APPLIED.name());
        assertThat(row.failureCode()).isNull();
        assertThat(head(fx.editor, fx.projectId)).isEqualTo(headBefore + 1);
    }

    private void assertKeyRevoked(Fixture fx, UUID proposalId, long headBefore) {
        HttpExchange denied = fx.editor.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                MediaType.APPLICATION_JSON,
                Map.of("expectedHead", headBefore));
        assertThat(denied.status()).isEqualTo(409);
        assertThat(json.readTree(denied.body()).path("code").asString()).isEqualTo("PROPOSAL_KEY_REVOKED");
        ChangeProposalRow row = load(proposalId);
        assertThat(row.status()).isEqualTo(ProposalStatus.REJECTED.name());
        assertThat(row.failureCode()).isEqualTo("KEY_REVOKED");
        assertThat(head(fx.editor, fx.projectId)).isEqualTo(headBefore);
    }

    private UUID propose(String apiKey, String projectId, List<String> names) throws Exception {
        try (McpSyncClient client = mcpClient(apiKey)) {
            client.initialize();
            CallToolResult result = client.callTool(CallToolRequest.builder("propose_create_entities")
                    .arguments(Map.of(
                            "projectId", projectId, "entityType", "CLASS", "names", names, "parents", List.of(THING)))
                    .build());
            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            return UUID.fromString(
                    readToolJson(result).path("result").path("proposalId").asString());
        }
    }

    private long head(Api api, String projectId) {
        JsonNode page = api.get("/api/projects/" + projectId + "/revisions", Map.of("page", "0", "size", "1"));
        if (page.path("total").asLong() == 0 || page.path("revisions").isEmpty()) {
            return 0;
        }
        return page.path("revisions").get(0).path("revNo").asLong();
    }

    private ChangeProposalRow load(UUID proposalId) {
        return jdbc.sql("""
                        select status, failure_code
                        from change_proposal where proposal_id = ?
                        """)
                .param(proposalId)
                .query((rs, row) -> new ChangeProposalRow(rs.getString("status"), rs.getString("failure_code")))
                .optional()
                .orElseThrow();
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
        return new Fixture(admin, projectId, viewerId, editorId, viewer, editor);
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

    private Issued issueProposeKey(Api api, String name) {
        JsonNode issued = api.json(HttpMethod.POST, "/api/me/api-keys", 201, Map.of("name", name, "scope", "PROPOSE"));
        return new Issued(
                UUID.fromString(issued.path("keyId").asString()),
                issued.path("apiKey").asString());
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
                    : ProposalKeyRevocationTest.this.json.writeValueAsString(body);
            HttpExchange response = exchange(method, path, contentType, payload);
            assertThat(response.status()).as(response.body()).isEqualTo(status);
            if (response.body() == null || response.body().isBlank()) {
                return ProposalKeyRevocationTest.this.json.missingNode();
            }
            return ProposalKeyRevocationTest.this.json.readTree(response.body());
        }

        JsonNode get(String path, Map<String, String> query) {
            return client.get()
                    .uri(uriBuilder -> {
                        uriBuilder.path(path);
                        query.forEach(uriBuilder::queryParam);
                        return uriBuilder.build();
                    })
                    .exchange((request, response) -> {
                        byte[] bytes = response.getBody().readAllBytes();
                        captureCookies(response.getHeaders());
                        String body = new String(bytes, StandardCharsets.UTF_8);
                        assertThat(response.getStatusCode().value()).as(body).isEqualTo(200);
                        return ProposalKeyRevocationTest.this.json.readTree(body);
                    });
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

    private record Fixture(Api admin, String projectId, String viewerId, String editorId, Api viewer, Api editor) {}

    private record Issued(UUID keyId, String plaintext) {}

    private record HttpExchange(int status, String body) {}

    private record ChangeProposalRow(String status, String failureCode) {}
}
