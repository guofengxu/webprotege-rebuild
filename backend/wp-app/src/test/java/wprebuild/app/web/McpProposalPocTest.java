package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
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
            "wp.data-dir=${java.io.tmpdir}/webprotege-rebuild-p8-01",
            "wp.bootstrap.admin.username=admin",
            "wp.bootstrap.admin.password=admin-password",
            "wp.bootstrap.admin.email=admin@example.com",
            "wp.cors.allowed-origins=http://127.0.0.1:5173",
            "server.shutdown=immediate"
        })
class McpProposalPocTest {

    private static final String ADMIN_PASSWORD = "admin-password";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String THING = OWLRDFVocabulary.OWL_THING.getIRI().toString();

    private final JsonMapper json = JsonMapper.builder().build();

    private final List<AutoCloseable> open = new ArrayList<>();

    private final JdbcClient jdbc;

    @LocalServerPort
    private int port;

    McpProposalPocTest(JdbcClient jdbc) {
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
    void viewer_can_propose_and_editor_approval_creates_entities() throws Exception {
        Fixture fx = fixture();
        long headBefore = head(fx.editor, fx.projectId);
        JsonNode proposed = propose(fx.viewerKey, fx.projectId, List.of("Alpha", "Beta"));
        assertThat(proposed.path("result").path("status").asString()).isEqualTo("PENDING");
        UUID proposalId =
                UUID.fromString(proposed.path("result").path("proposalId").asString());
        assertThat(head(fx.editor, fx.projectId)).isEqualTo(headBefore);

        JsonNode approved = fx.editor.json(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                200,
                expectedHead(fx.editor, fx.projectId));
        assertThat(approved.path("status").asString()).isEqualTo("APPLIED");
        long newHead = approved.path("revision").asLong();
        assertThat(newHead).isEqualTo(headBefore + 1);
        assertThat(head(fx.editor, fx.projectId)).isEqualTo(newHead);

        JsonNode children =
                fx.editor.get("/api/projects/" + fx.projectId + "/hierarchies/class/children", Map.of("parent", THING));
        assertThat(displayNames(children)).contains("Alpha", "Beta");

        ChangeProposalRow row = load(proposalId);
        assertThat(row.status()).isEqualTo(ProposalStatus.APPLIED.name());
        assertThat(row.revNo()).isEqualTo(newHead);
        JsonNode history =
                fx.editor.get("/api/projects/" + fx.projectId + "/revisions", Map.of("page", "0", "size", "1"));
        assertThat(history.path("revisions").get(0).path("userId").asString()).isEqualTo(fx.editorId);
        assertThat(history.path("revisions").get(0).path("revNo").asLong()).isEqualTo(newHead);
        assertThat(history.path("revisions").get(0).path("description").asString())
                .endsWith(" [MCP proposal " + proposalId + "]");
        JsonNode arguments = json.readTree(row.arguments());
        assertThat(texts(arguments.path("names"))).containsExactly("Alpha", "Beta");
    }

    @Test
    void rest_create_entities_revision_description_has_no_mcp_mark() throws Exception {
        Fixture fx = fixture();
        fx.editor.json(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/entities",
                201,
                Map.of("entityType", "CLASS", "names", List.of("DirectClass"), "parents", List.of(THING)));
        JsonNode history =
                fx.editor.get("/api/projects/" + fx.projectId + "/revisions", Map.of("page", "0", "size", "1"));
        String description =
                history.path("revisions").get(0).path("description").asString();
        assertThat(description).isEqualTo("Created class DirectClass");
        assertThat(description).doesNotContain("[MCP proposal");
        assertThat(history.path("revisions").get(0).path("userId").asString()).isEqualTo(fx.editorId);
    }

    @Test
    void concurrent_approve_applies_once() throws Exception {
        Fixture fx = fixture();
        long headBefore = head(fx.editor, fx.projectId);
        UUID proposalId = UUID.fromString(propose(fx.viewerKey, fx.projectId, List.of("OnlyOnce"))
                .path("result")
                .path("proposalId")
                .asString());
        Map<String, Long> approveBody = expectedHead(fx.editor, fx.projectId);
        int threads = 10;
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger conflict = new AtomicInteger();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> jobs = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                jobs.add(pool.submit(() -> {
                    start.await();
                    HttpExchange response = fx.editor.exchange(
                            HttpMethod.POST,
                            "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                            MediaType.APPLICATION_JSON,
                            approveBody);
                    if (response.status() == 200) {
                        ok.incrementAndGet();
                    } else {
                        assertThat(response.status()).isEqualTo(409);
                        assertThat(json.readTree(response.body()).path("code").asString())
                                .isEqualTo("PROPOSAL_NOT_PENDING");
                        conflict.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> job : jobs) {
                job.get(30, TimeUnit.SECONDS);
            }
        }
        assertThat(ok.get()).isEqualTo(1);
        assertThat(conflict.get()).isEqualTo(9);
        assertThat(head(fx.editor, fx.projectId)).isEqualTo(headBefore + 1);
    }

    @Test
    void api_key_cannot_approve() throws Exception {
        Fixture fx = fixture();
        UUID proposalId = UUID.fromString(propose(fx.viewerKey, fx.projectId, List.of("KeyBlocked"))
                .path("result")
                .path("proposalId")
                .asString());
        assertForbiddenKey(fx.viewerKey, fx.projectId, proposalId);
        assertForbiddenKey(fx.editorKey, fx.projectId, proposalId);
        assertThat(load(proposalId).status()).isEqualTo(ProposalStatus.PENDING.name());
    }

    @Test
    void viewer_approve_is_denied_then_editor_succeeds() throws Exception {
        Fixture fx = fixture();
        long headBefore = head(fx.editor, fx.projectId);
        UUID proposalId = UUID.fromString(propose(fx.viewerKey, fx.projectId, List.of("NeedsEditor"))
                .path("result")
                .path("proposalId")
                .asString());
        HttpExchange denied = fx.viewer.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                MediaType.APPLICATION_JSON,
                expectedHead(fx.viewer, fx.projectId));
        assertThat(denied.status()).isEqualTo(403);
        assertThat(json.readTree(denied.body()).path("code").asString()).isEqualTo("PERMISSION_DENIED");
        ChangeProposalRow afterDeny = load(proposalId);
        assertThat(afterDeny.status()).isEqualTo(ProposalStatus.PENDING.name());
        assertThat(afterDeny.claimedAt()).isNull();
        assertThat(head(fx.editor, fx.projectId)).isEqualTo(headBefore);
        fx.editor.json(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                200,
                expectedHead(fx.editor, fx.projectId));
        assertThat(head(fx.editor, fx.projectId)).isEqualTo(headBefore + 1);
    }

    @Test
    void expired_proposal_returns_409() throws Exception {
        Fixture fx = fixture();
        long headBefore = head(fx.editor, fx.projectId);
        UUID proposalId = UUID.fromString(propose(fx.viewerKey, fx.projectId, List.of("Stale"))
                .path("result")
                .path("proposalId")
                .asString());
        jdbc.sql("update change_proposal set expires_at = now() - interval '1 second' where proposal_id = ?")
                .param(proposalId)
                .update();
        HttpExchange expired = fx.editor.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                MediaType.APPLICATION_JSON,
                expectedHead(fx.editor, fx.projectId));
        assertThat(expired.status()).isEqualTo(409);
        assertThat(json.readTree(expired.body()).path("code").asString()).isEqualTo("PROPOSAL_EXPIRED");
        assertThat(head(fx.editor, fx.projectId)).isEqualTo(headBefore);
    }

    @Test
    void tools_list_has_no_decision_tools() throws Exception {
        Fixture fx = fixture();
        try (McpSyncClient client = mcpClient(fx.viewerKey)) {
            client.initialize();
            List<String> names =
                    client.listTools().tools().stream().map(Tool::name).toList();
            assertThat(names).contains("propose_create_entities");
            assertThat(names)
                    .noneMatch(name -> name.contains("approve")
                            || name.contains("reject")
                            || name.contains("withdraw")
                            || name.contains("resolve"));
        }
    }

    @Test
    void invalid_arguments_do_not_insert_a_row() throws Exception {
        Fixture fx = fixture();
        long before = countProposals();
        try (McpSyncClient client = mcpClient(fx.viewerKey)) {
            client.initialize();
            CallToolResult tooMany = client.callTool(CallToolRequest.builder("propose_create_entities")
                    .arguments(Map.of(
                            "projectId",
                            fx.projectId,
                            "entityType",
                            "CLASS",
                            "names",
                            IntStream.range(0, 51).mapToObj(i -> "N" + i).toList()))
                    .build());
            assertThat(tooMany.isError()).isTrue();
            assertThat(readToolJson(tooMany).path("code").asString()).isEqualTo("VALIDATION_FAILED");

            CallToolResult missingType = client.callTool(CallToolRequest.builder("propose_create_entities")
                    .arguments(Map.of("projectId", fx.projectId, "names", List.of("NoType")))
                    .build());
            assertThat(missingType.isError()).isTrue();
            assertThat(readToolJson(missingType).path("code").asString()).isEqualTo("VALIDATION_FAILED");
        }
        assertThat(countProposals()).isEqualTo(before);
    }

    @Test
    void approve_without_csrf_is_forbidden() throws Exception {
        Fixture fx = fixture();
        UUID proposalId = UUID.fromString(propose(fx.viewerKey, fx.projectId, List.of("Csrf"))
                .path("result")
                .path("proposalId")
                .asString());
        HttpRequest request = HttpRequest.newBuilder(URI.create(
                        baseUrl() + "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve"))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.COOKIE, fx.editor.cookieHeader())
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(403);
        }
        assertThat(load(proposalId).status()).isEqualTo(ProposalStatus.PENDING.name());
    }

    @Test
    void approve_on_another_project_is_not_found() throws Exception {
        Fixture fx = fixture();
        String otherId = createProject(fx.admin, "Other");
        fx.admin.json(
                HttpMethod.PUT,
                "/api/projects/" + otherId + "/members/" + fx.editorId,
                200,
                Map.of("role", "CAN_EDIT"));
        long headA = head(fx.editor, fx.projectId);
        long headB = head(fx.editor, otherId);
        UUID proposalId = UUID.fromString(propose(fx.viewerKey, fx.projectId, List.of("WrongProject"))
                .path("result")
                .path("proposalId")
                .asString());
        HttpExchange missing = fx.editor.exchange(
                HttpMethod.POST,
                "/api/projects/" + otherId + "/proposals/" + proposalId + "/approve",
                MediaType.APPLICATION_JSON,
                expectedHead(fx.editor, otherId));
        assertThat(missing.status()).isEqualTo(404);
        assertThat(head(fx.editor, fx.projectId)).isEqualTo(headA);
        assertThat(head(fx.editor, otherId)).isEqualTo(headB);
        assertThat(load(proposalId).status()).isEqualTo(ProposalStatus.PENDING.name());
    }

    private void assertForbiddenKey(String apiKey, String projectId, UUID proposalId) {
        HttpExchange response = rawApiKey(
                HttpMethod.POST, "/api/projects/" + projectId + "/proposals/" + proposalId + "/approve", apiKey);
        assertThat(response.status()).isEqualTo(403);
        assertThat(json.readTree(response.body()).path("code").asString()).isEqualTo("API_KEY_NOT_ALLOWED");
    }

    private HttpExchange rawApiKey(HttpMethod method, String path, String apiKey) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(30));
        RestClient client =
                RestClient.builder().baseUrl(baseUrl()).requestFactory(factory).build();
        return client.method(method)
                .uri(path)
                .header(ApiKeyAuthenticationFilter.HEADER, apiKey)
                .exchange((request, response) -> {
                    byte[] bytes = response.getBody().readAllBytes();
                    return new HttpExchange(
                            response.getStatusCode().value(), new String(bytes, StandardCharsets.UTF_8));
                });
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

    private Map<String, Long> expectedHead(Api api, String projectId) {
        return Map.of("expectedHead", head(api, projectId));
    }

    private long head(Api api, String projectId) {
        JsonNode page = api.get("/api/projects/" + projectId + "/revisions", Map.of("page", "0", "size", "1"));
        if (page.path("total").asLong() == 0 || page.path("revisions").isEmpty()) {
            return 0;
        }
        return page.path("revisions").get(0).path("revNo").asLong();
    }

    private long countProposals() {
        return jdbc.sql("select count(*) from change_proposal")
                .query(Long.class)
                .single();
    }

    private ChangeProposalRow load(UUID proposalId) {
        return jdbc.sql("""
                        select status, claimed_at, rev_no, arguments::text as arguments
                        from change_proposal where proposal_id = ?
                        """)
                .param(proposalId)
                .query((rs, row) -> new ChangeProposalRow(
                        rs.getString("status"),
                        rs.getTimestamp("claimed_at"),
                        rs.getObject("rev_no", Long.class),
                        rs.getString("arguments")))
                .optional()
                .orElseThrow();
    }

    private Fixture fixture() {
        Api admin = session();
        admin.login("admin", ADMIN_PASSWORD);
        String projectId =
                createProject(admin, "P8-01 " + UUID.randomUUID().toString().substring(0, 8));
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
        return new Fixture(
                admin,
                projectId,
                viewerId,
                editorId,
                viewer,
                editor,
                issueApiKey(viewer, "viewer-key"),
                issueApiKey(editor, "editor-key"));
    }

    private String createProject(Api api, String name) {
        JsonNode created =
                api.json(HttpMethod.POST, "/api/projects", 201, Map.of("name", name, "description", "p8-01"));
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

    private static List<String> displayNames(JsonNode nodes) {
        List<String> values = new ArrayList<>();
        if (nodes != null && nodes.isArray()) {
            nodes.forEach(node -> values.add(node.path("displayName").asString()));
        }
        return values;
    }

    private static List<String> texts(JsonNode nodes) {
        List<String> values = new ArrayList<>();
        nodes.forEach(node -> values.add(node.asString()));
        return values;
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
                    : McpProposalPocTest.this.json.writeValueAsString(body);
            HttpExchange response = exchange(method, path, contentType, payload);
            assertThat(response.status()).as(response.body()).isEqualTo(status);
            if (response.body() == null || response.body().isBlank()) {
                return McpProposalPocTest.this.json.missingNode();
            }
            return McpProposalPocTest.this.json.readTree(response.body());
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
                        return McpProposalPocTest.this.json.readTree(body);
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
            Api admin,
            String projectId,
            String viewerId,
            String editorId,
            Api viewer,
            Api editor,
            String viewerKey,
            String editorKey) {}

    private record HttpExchange(int status, String body) {}

    private record ChangeProposalRow(String status, java.sql.Timestamp claimedAt, Long revNo, String arguments) {}
}
