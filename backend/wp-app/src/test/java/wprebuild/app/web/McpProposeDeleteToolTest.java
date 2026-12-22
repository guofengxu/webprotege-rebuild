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
import wprebuild.app.ontology.DescribeEntities;
import wprebuild.app.proposal.ProposalStatus;
import wprebuild.app.support.TestcontainersConfiguration;
import wprebuild.app.web.proposal.DeleteEntitiesExecutor;
import wprebuild.app.web.security.ApiKeyAuthenticationFilter;

/**
 * MCP {@code propose_delete_entities} (P8-07).
 *
 * <p>GateGuard facts: called by Surefire {@code McpProposeDeleteToolTest} via
 * tasks/P8/P8-07-propose-delete-tool.md line 49 ({@code -Dtest='...,McpProposeDeleteToolTest,...'})
 * and {@code python tools/task.py test P8-07}; Glob found McpProposeFrameToolTest /
 * McpProposalPocTest / McpProposalReadToolsTest, no McpProposeDeleteToolTest; JDBC reads
 * change_proposal columns status, claimed_at, failure_code (no writes of data files); user asked
 * 完成P8-07.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@TestPropertySource(
        properties = {
            "wp.data-dir=${java.io.tmpdir}/webprotege-rebuild-p8-07",
            "wp.bootstrap.admin.username=admin",
            "wp.bootstrap.admin.password=admin-password",
            "wp.bootstrap.admin.email=admin@example.com",
            "wp.cors.allowed-origins=http://127.0.0.1:5173",
            "server.shutdown=immediate"
        })
class McpProposeDeleteToolTest {

    private static final String ADMIN_PASSWORD = "admin-password";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String THING = OWLRDFVocabulary.OWL_THING.getIRI().toString();

    private static final String TOP_OBJECT =
            OWLRDFVocabulary.OWL_TOP_OBJECT_PROPERTY.getIRI().toString();

    private static final String MISSING = "http://example.org/missing-entity";

    private final JsonMapper json = JsonMapper.builder().build();

    private final List<AutoCloseable> open = new ArrayList<>();

    private final JdbcClient jdbc;

    @LocalServerPort
    private int port;

    McpProposeDeleteToolTest(JdbcClient jdbc) {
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
    void viewer_can_propose_delete_and_editor_approval_removes_entities() throws Exception {
        Fixture fx = fixture();
        Created pallet = createNamed(fx, "CLASS", "Pallet", List.of(THING));
        Created hasPart = createNamed(fx, "OBJECT_PROPERTY", "hasPart", List.of(TOP_OBJECT));
        long headBefore = head(fx.editor, fx.projectId);

        JsonNode proposed = propose(fx.viewerKey, fx.projectId, List.of(pallet.iri(), hasPart.iri()));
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

        JsonNode history =
                fx.editor.get("/api/projects/" + fx.projectId + "/revisions", Map.of("page", "0", "size", "1"));
        assertThat(history.path("revisions").get(0).path("description").asString())
                .endsWith(" [MCP proposal " + proposalId + "]");
        assertThat(history.path("revisions").get(0).path("userId").asString()).isEqualTo(fx.editorId);
        assertThat(load(proposalId).status()).isEqualTo(ProposalStatus.APPLIED.name());

        HttpExchange missingClass = fx.editor.exchange(
                HttpMethod.GET, "/api/projects/" + fx.projectId + "/frames/class?iri=" + pallet.iri(), null, null);
        assertThat(missingClass.status()).isEqualTo(404);
        JsonNode objectChildren = fx.editor.get(
                "/api/projects/" + fx.projectId + "/hierarchies/object-property/children",
                Map.of("parent", TOP_OBJECT));
        assertThat(displayNames(objectChildren)).doesNotContain("hasPart");
    }

    @Test
    void one_hundred_and_one_iris_are_validation_failed_and_insert_nothing() throws Exception {
        Fixture fx = fixture();
        long before = countProposals();
        List<String> iris = IntStream.rangeClosed(1, DescribeEntities.MAX_IRIS + 1)
                .mapToObj(i -> "http://example.org/e" + i)
                .toList();
        try (McpSyncClient client = mcpClient(fx.viewerKey)) {
            client.initialize();
            CallToolResult result = client.callTool(CallToolRequest.builder(DeleteEntitiesExecutor.TOOL)
                    .arguments(Map.of("projectId", fx.projectId, "iris", iris))
                    .build());
            assertThat(result.isError()).isTrue();
            assertThat(readToolJson(result).path("code").asString()).isEqualTo("VALIDATION_FAILED");
        }
        assertThat(countProposals()).isEqualTo(before);
    }

    @Test
    void commenter_approve_is_denied_then_editor_succeeds() throws Exception {
        Fixture fx = fixture();
        Created pallet = createNamed(fx, "CLASS", "Pallet", List.of(THING));
        long headBefore = head(fx.editor, fx.projectId);
        UUID proposalId = UUID.fromString(propose(fx.viewerKey, fx.projectId, List.of(pallet.iri()))
                .path("result")
                .path("proposalId")
                .asString());

        HttpExchange denied = fx.commenter.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                MediaType.APPLICATION_JSON,
                expectedHead(fx.commenter, fx.projectId));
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
        HttpExchange gone = fx.editor.exchange(
                HttpMethod.GET, "/api/projects/" + fx.projectId + "/frames/class?iri=" + pallet.iri(), null, null);
        assertThat(gone.status()).isEqualTo(404);
    }

    @Test
    void summary_lists_display_names_types_truncation_and_missing() throws Exception {
        Fixture fx = fixture();
        String longName = "A".repeat(70);
        Created longClass = createNamed(fx, "CLASS", longName, List.of(THING));
        Created hasPart = createNamed(fx, "OBJECT_PROPERTY", "hasPart", List.of(TOP_OBJECT));
        List<String> many = IntStream.rangeClosed(1, 21)
                .mapToObj(i -> "Zone%02d".formatted(i))
                .toList();
        JsonNode created = fx.editor.json(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/entities",
                201,
                Map.of("entityType", "CLASS", "names", many, "parents", List.of(THING)));
        List<String> iris = new ArrayList<>();
        iris.add(longClass.iri());
        iris.add(hasPart.iri());
        created.path("entities").forEach(node -> iris.add(node.path("iri").asString()));
        iris.add(MISSING);
        long head = head(fx.editor, fx.projectId);

        JsonNode proposed = propose(fx.viewerKey, fx.projectId, iris);
        String summary = proposed.path("result").path("summary").asString();
        assertThat(quotedNames(summary)).hasSize(DeleteEntitiesExecutor.MAX_LISTED);
        assertThat(summary).contains("「" + longName.substring(0, DeleteEntitiesExecutor.NAME_LIMIT) + "」");
        assertThat(quotedNames(summary)).noneMatch(name -> name.length() > DeleteEntitiesExecutor.NAME_LIMIT);
        assertThat(summary).contains("类").contains("对象属性");
        assertThat(summary).contains(longClass.iri()).contains(hasPart.iri());
        assertThat(summary).contains("另 3 个");
        assertThat(summary).contains("1 个不存在");
        assertThat(summary).contains("提议基于修订 " + head);
        assertThat(summary).doesNotContain("{");
    }

    private Created createNamed(Fixture fx, String owlType, String name, List<String> parents) {
        JsonNode created = fx.editor.json(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/entities",
                201,
                Map.of("entityType", owlType, "names", List.of(name), "parents", parents));
        JsonNode node = created.path("entities").get(0);
        return new Created(node.path("iri").asString(), node.path("displayName").asString());
    }

    private JsonNode propose(String apiKey, String projectId, List<String> iris) throws Exception {
        try (McpSyncClient client = mcpClient(apiKey)) {
            client.initialize();
            CallToolResult result = client.callTool(CallToolRequest.builder(DeleteEntitiesExecutor.TOOL)
                    .arguments(Map.of("projectId", projectId, "iris", iris))
                    .build());
            assertThat(result.isError()).as(String.valueOf(result)).isNotEqualTo(Boolean.TRUE);
            return readToolJson(result);
        }
    }

    private static List<String> quotedNames(String summary) {
        List<String> names = new ArrayList<>();
        int from = 0;
        while (from < summary.length()) {
            int open = summary.indexOf('「', from);
            int close = summary.indexOf('」', open + 1);
            if (open < 0 || close < 0) {
                break;
            }
            names.add(summary.substring(open + 1, close));
            from = close + 1;
        }
        return names;
    }

    private static List<String> displayNames(JsonNode nodes) {
        List<String> values = new ArrayList<>();
        nodes.forEach(node -> values.add(node.path("displayName").asString()));
        return values;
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
                        select status, claimed_at, failure_code
                        from change_proposal where proposal_id = ?
                        """)
                .param(proposalId)
                .query((rs, row) -> new ChangeProposalRow(
                        rs.getString("status"), rs.getTimestamp("claimed_at"), rs.getString("failure_code")))
                .optional()
                .orElseThrow();
    }

    private Fixture fixture() {
        Api admin = session();
        admin.login("admin", ADMIN_PASSWORD);
        String projectId =
                createProject(admin, "P8-07 " + UUID.randomUUID().toString().substring(0, 8));
        String viewerId = createUser(admin, "viewer");
        String commenterId = createUser(admin, "commenter");
        String editorId = createUser(admin, "editor");
        admin.json(
                HttpMethod.PUT, "/api/projects/" + projectId + "/members/" + viewerId, 200, Map.of("role", "CAN_VIEW"));
        admin.json(
                HttpMethod.PUT,
                "/api/projects/" + projectId + "/members/" + commenterId,
                200,
                Map.of("role", "CAN_COMMENT"));
        admin.json(
                HttpMethod.PUT, "/api/projects/" + projectId + "/members/" + editorId, 200, Map.of("role", "CAN_EDIT"));
        Api viewer = session();
        viewer.login(viewerId, "user-password");
        Api commenter = session();
        commenter.login(commenterId, "user-password");
        Api editor = session();
        editor.login(editorId, "user-password");
        return new Fixture(projectId, editorId, viewer, commenter, editor, issueApiKey(viewer, "viewer-key"));
    }

    private String createProject(Api api, String name) {
        JsonNode created =
                api.json(HttpMethod.POST, "/api/projects", 201, Map.of("name", name, "description", "p8-07"));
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
                    : McpProposeDeleteToolTest.this.json.writeValueAsString(body);
            HttpExchange response = exchange(method, path, contentType, payload);
            assertThat(response.status()).as(response.body()).isEqualTo(status);
            if (response.body() == null || response.body().isBlank()) {
                return McpProposeDeleteToolTest.this.json.missingNode();
            }
            return McpProposeDeleteToolTest.this.json.readTree(response.body());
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
                        return McpProposeDeleteToolTest.this.json.readTree(body);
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
            String projectId, String editorId, Api viewer, Api commenter, Api editor, String viewerKey) {}

    private record HttpExchange(int status, String body) {}

    private record ChangeProposalRow(String status, java.sql.Timestamp claimedAt, String failureCode) {}

    private record Created(String iri, String name) {}
}
