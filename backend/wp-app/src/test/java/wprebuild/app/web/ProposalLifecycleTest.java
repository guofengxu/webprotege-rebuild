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

/**
 * HTTP lifecycle for change proposals (P8-04).
 *
 * <p>GateGuard facts: called by Surefire ProposalLifecycleTest via tasks/P8/P8-04-proposal-lifecycle.md
 * line 68; Glob found McpProposalPocTest / ProposalKeyRevocationTest / ChangeProposalRepositoryTest
 * only; tests update change_proposal.expires_at / claimed_at (timestamptz); user asked 完成任务卡
 * P8-04-proposal-lifecycle.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@TestPropertySource(
        properties = {
            "wp.data-dir=${java.io.tmpdir}/webprotege-rebuild-p8-04",
            "wp.bootstrap.admin.username=admin",
            "wp.bootstrap.admin.password=admin-password",
            "wp.bootstrap.admin.email=admin@example.com",
            "wp.cors.allowed-origins=http://127.0.0.1:5173",
            "server.shutdown=immediate"
        })
class ProposalLifecycleTest {

    private static final String ADMIN_PASSWORD = "admin-password";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String THING = OWLRDFVocabulary.OWL_THING.getIRI().toString();

    private final JsonMapper json = JsonMapper.builder().build();

    private final List<AutoCloseable> open = new ArrayList<>();

    private final JdbcClient jdbc;

    @LocalServerPort
    private int port;

    ProposalLifecycleTest(JdbcClient jdbc) {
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
    void lists_and_gets_proposals_with_readout_states_and_key_visibility() throws Exception {
        Fixture fx = fixture();
        UUID first = propose(fx, List.of("First"));
        UUID second = propose(fx, List.of("Second"));
        JsonNode page =
                fx.editor.get("/api/projects/" + fx.projectId + "/proposals", Map.of("page", "0", "size", "20"));
        assertThat(page.path("total").asLong()).isGreaterThanOrEqualTo(2);
        assertThat(page.path("proposals").get(0).path("proposalId").asString()).isEqualTo(second.toString());
        assertThat(page.path("proposals").get(0).path("state").asString()).isEqualTo("PENDING");
        assertThat(page.path("proposals").get(0).path("apiKeyName").isNull()).isTrue();
        assertThat(page.path("proposals").get(0).path("keyRevoked").asBoolean()).isFalse();

        JsonNode asProposer = fx.viewer.get("/api/projects/" + fx.projectId + "/proposals/" + first, Map.of());
        assertThat(asProposer.path("state").asString()).isEqualTo("PENDING");
        assertThat(asProposer.path("apiKeyName").asString()).isEqualTo("viewer-key");
        assertThat(asProposer.path("keyRevoked").asBoolean()).isFalse();
        assertThat(asProposer.path("arguments").path("entityType").asString()).isEqualTo("CLASS");
        assertThat(asProposer.path("description").asString()).isEqualTo("");

        JsonNode asEditor = fx.editor.get("/api/projects/" + fx.projectId + "/proposals/" + first, Map.of());
        assertThat(asEditor.path("apiKeyName").isNull()).isTrue();
        assertThat(asEditor.path("keyRevoked").asBoolean()).isFalse();

        jdbc.sql("update change_proposal set expires_at = now() - interval '1 second' where proposal_id = ?")
                .param(first)
                .update();
        assertThat(fx.editor
                        .get("/api/projects/" + fx.projectId + "/proposals/" + first, Map.of())
                        .path("state")
                        .asString())
                .isEqualTo("EXPIRED");
        JsonNode expiredFilter = fx.editor.get(
                "/api/projects/" + fx.projectId + "/proposals", Map.of("state", "EXPIRED", "page", "0", "size", "20"));
        assertThat(ids(expiredFilter)).contains(first.toString());

        jdbc.sql("""
                        update change_proposal
                        set status = 'EXECUTING', claimed_at = now() - interval '16 minutes'
                        where proposal_id = ?
                        """).param(second).update();
        assertThat(fx.editor
                        .get("/api/projects/" + fx.projectId + "/proposals/" + second, Map.of())
                        .path("state")
                        .asString())
                .isEqualTo("UNKNOWN");
    }

    @Test
    void key_revoked_is_visible_to_everyone_and_hides_the_key_name() throws Exception {
        Fixture fx = fixture();
        UUID proposalId = propose(fx, List.of("RevokeVisible"));
        JsonNode keys = fx.viewer.get("/api/me/api-keys", Map.of());
        String keyId = keys.get(0).path("keyId").asString();
        fx.viewer.json(HttpMethod.DELETE, "/api/me/api-keys/" + keyId, 204, null);
        JsonNode viewerView = fx.viewer.get("/api/projects/" + fx.projectId + "/proposals/" + proposalId, Map.of());
        JsonNode editorView = fx.editor.get("/api/projects/" + fx.projectId + "/proposals/" + proposalId, Map.of());
        assertThat(viewerView.path("keyRevoked").asBoolean()).isTrue();
        assertThat(editorView.path("keyRevoked").asBoolean()).isTrue();
        assertThat(viewerView.path("apiKeyName").isNull()).isTrue();
        assertThat(editorView.path("apiKeyName").isNull()).isTrue();
    }

    @Test
    void editor_rejects_and_viewer_cannot() throws Exception {
        Fixture fx = fixture();
        UUID proposalId = propose(fx, List.of("ToReject"));
        HttpExchange denied = fx.viewer.exchange(
                HttpMethod.POST, "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/reject", null, null);
        assertThat(denied.status()).isEqualTo(403);
        assertThat(json.readTree(denied.body()).path("code").asString()).isEqualTo("PERMISSION_DENIED");
        HttpExchange rejected = fx.editor.exchange(
                HttpMethod.POST, "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/reject", null, null);
        assertThat(rejected.status()).isEqualTo(204);
        assertThat(fx.editor
                        .get("/api/projects/" + fx.projectId + "/proposals/" + proposalId, Map.of())
                        .path("state")
                        .asString())
                .isEqualTo("REJECTED");
    }

    @Test
    void proposer_with_view_role_can_withdraw_others_cannot() throws Exception {
        Fixture fx = fixture();
        UUID proposalId = propose(fx, List.of("ToWithdraw"));
        HttpExchange denied = fx.editor.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/withdraw",
                null,
                null);
        assertThat(denied.status()).isEqualTo(403);
        assertThat(json.readTree(denied.body()).path("code").asString()).isEqualTo("PERMISSION_DENIED");
        HttpExchange withdrawn = fx.viewer.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/withdraw",
                null,
                null);
        assertThat(withdrawn.status()).isEqualTo(204);
        JsonNode detail = fx.editor.get("/api/projects/" + fx.projectId + "/proposals/" + proposalId, Map.of());
        assertThat(detail.path("state").asString()).isEqualTo("REJECTED");
        assertThat(detail.path("failureCode").asString()).isEqualTo("WITHDRAWN");
    }

    @Test
    void resolve_only_accepts_unknown_and_supports_applied_and_abandoned() throws Exception {
        Fixture fx = fixture();
        UUID notTimedOut = propose(fx, List.of("StillRunning"));
        jdbc.sql("update change_proposal set status = 'EXECUTING', claimed_at = now() where proposal_id = ?")
                .param(notTimedOut)
                .update();
        HttpExchange tooSoon = fx.editor.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + notTimedOut + "/resolve",
                MediaType.APPLICATION_JSON,
                Map.of("outcome", "ABANDONED"));
        assertThat(tooSoon.status()).isEqualTo(409);
        assertThat(json.readTree(tooSoon.body()).path("code").asString()).isEqualTo("PROPOSAL_NOT_UNKNOWN");

        UUID appliedId = propose(fx, List.of("UnknownApplied"));
        jdbc.sql("""
                        update change_proposal
                        set status = 'EXECUTING', claimed_at = now() - interval '16 minutes', base_revision = 0
                        where proposal_id = ?
                        """).param(appliedId).update();
        HttpExchange applied = fx.editor.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + appliedId + "/resolve",
                MediaType.APPLICATION_JSON,
                Map.of("outcome", "APPLIED", "revision", 1));
        assertThat(applied.status()).isEqualTo(204);
        JsonNode appliedDetail = fx.editor.get("/api/projects/" + fx.projectId + "/proposals/" + appliedId, Map.of());
        assertThat(appliedDetail.path("state").asString()).isEqualTo("APPLIED");
        assertThat(appliedDetail.path("revNo").asLong()).isEqualTo(1);

        UUID abandonedId = propose(fx, List.of("UnknownAbandoned"));
        jdbc.sql("""
                        update change_proposal
                        set status = 'EXECUTING', claimed_at = now() - interval '16 minutes'
                        where proposal_id = ?
                        """).param(abandonedId).update();
        HttpExchange abandoned = fx.editor.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + abandonedId + "/resolve",
                MediaType.APPLICATION_JSON,
                Map.of("outcome", "ABANDONED"));
        assertThat(abandoned.status()).isEqualTo(204);
        JsonNode abandonedDetail =
                fx.editor.get("/api/projects/" + fx.projectId + "/proposals/" + abandonedId, Map.of());
        assertThat(abandonedDetail.path("state").asString()).isEqualTo("FAILED");
        assertThat(abandonedDetail.path("failureCode").asString()).isEqualTo("ABANDONED");
    }

    @Test
    void approve_requires_matching_expected_head() throws Exception {
        Fixture fx = fixture();
        UUID proposalId = propose(fx, List.of("StaleView"));
        long head = head(fx.editor, fx.projectId);
        HttpExchange stale = fx.editor.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                MediaType.APPLICATION_JSON,
                Map.of("expectedHead", head + 1));
        assertThat(stale.status()).isEqualTo(409);
        assertThat(json.readTree(stale.body()).path("code").asString()).isEqualTo("PROPOSAL_VIEW_STALE");
        assertThat(fx.editor
                        .get("/api/projects/" + fx.projectId + "/proposals/" + proposalId, Map.of())
                        .path("state")
                        .asString())
                .isEqualTo("PENDING");

        HttpExchange missing = fx.editor.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                MediaType.APPLICATION_JSON,
                Map.of());
        assertThat(missing.status()).isEqualTo(400);
        assertThat(json.readTree(missing.body()).path("code").asString()).isEqualTo("VALIDATION_FAILED");
    }

    @Test
    void other_project_path_is_not_found_for_every_endpoint() throws Exception {
        Fixture fx = fixture();
        String otherId = createProject(fx.admin, "Other");
        fx.admin.json(
                HttpMethod.PUT,
                "/api/projects/" + otherId + "/members/" + fx.editorId,
                200,
                Map.of("role", "CAN_EDIT"));
        UUID proposalId = propose(fx, List.of("WrongProject"));
        String prefix = "/api/projects/" + otherId + "/proposals/" + proposalId;
        assertThat(fx.editor.exchange(HttpMethod.GET, prefix, null, null).status())
                .isEqualTo(404);
        assertThat(fx.editor
                        .exchange(
                                HttpMethod.POST,
                                prefix + "/approve",
                                MediaType.APPLICATION_JSON,
                                Map.of("expectedHead", head(fx.editor, otherId)))
                        .status())
                .isEqualTo(404);
        assertThat(fx.editor
                        .exchange(HttpMethod.POST, prefix + "/reject", null, null)
                        .status())
                .isEqualTo(404);
        assertThat(fx.editor
                        .exchange(HttpMethod.POST, prefix + "/withdraw", null, null)
                        .status())
                .isEqualTo(404);
        assertThat(fx.editor
                        .exchange(
                                HttpMethod.POST,
                                prefix + "/resolve",
                                MediaType.APPLICATION_JSON,
                                Map.of("outcome", "ABANDONED"))
                        .status())
                .isEqualTo(404);
    }

    private UUID propose(Fixture fx, List<String> names) throws Exception {
        try (McpSyncClient client = mcpClient(fx.viewerKey)) {
            client.initialize();
            CallToolResult result = client.callTool(CallToolRequest.builder("propose_create_entities")
                    .arguments(Map.of(
                            "projectId",
                            fx.projectId,
                            "entityType",
                            "CLASS",
                            "names",
                            names,
                            "parents",
                            List.of(THING)))
                    .build());
            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            TextContent text = (TextContent) result.content().getFirst();
            return UUID.fromString(
                    json.readTree(text.text()).path("result").path("proposalId").asString());
        }
    }

    private long head(Api api, String projectId) {
        JsonNode page = api.get("/api/projects/" + projectId + "/revisions", Map.of("page", "0", "size", "1"));
        if (page.path("total").asLong() == 0 || page.path("revisions").isEmpty()) {
            return 0;
        }
        return page.path("revisions").get(0).path("revNo").asLong();
    }

    private static List<String> ids(JsonNode page) {
        List<String> values = new ArrayList<>();
        page.path("proposals")
                .forEach(node -> values.add(node.path("proposalId").asString()));
        return values;
    }

    private Fixture fixture() {
        Api admin = session();
        admin.login("admin", ADMIN_PASSWORD);
        String projectId =
                createProject(admin, "P8-04 " + UUID.randomUUID().toString().substring(0, 8));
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
        return new Fixture(admin, projectId, viewerId, editorId, viewer, editor, issueApiKey(viewer, "viewer-key"));
    }

    private String createProject(Api api, String name) {
        JsonNode created =
                api.json(HttpMethod.POST, "/api/projects", 201, Map.of("name", name, "description", "p8-04"));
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
        return issued.path("apiKey").asString();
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
                    : ProposalLifecycleTest.this.json.writeValueAsString(body);
            HttpExchange response = exchange(method, path, contentType, payload);
            assertThat(response.status()).as(response.body()).isEqualTo(status);
            if (response.body() == null || response.body().isBlank()) {
                return ProposalLifecycleTest.this.json.missingNode();
            }
            return ProposalLifecycleTest.this.json.readTree(response.body());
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
                        return ProposalLifecycleTest.this.json.readTree(body);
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

    private record Fixture(
            Api admin, String projectId, String viewerId, String editorId, Api viewer, Api editor, String viewerKey) {}

    private record HttpExchange(int status, String body) {}
}
