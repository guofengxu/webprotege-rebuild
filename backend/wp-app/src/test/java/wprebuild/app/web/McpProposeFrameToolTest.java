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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.semanticweb.owlapi.vocab.OWL2Datatype;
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
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import wprebuild.app.proposal.ProposalStatus;
import wprebuild.app.support.TestcontainersConfiguration;
import wprebuild.app.web.security.ApiKeyAuthenticationFilter;

/**
 * MCP {@code propose_update_entity_frame} (P8-06).
 *
 * <p>GateGuard facts: called by Surefire {@code McpProposeFrameToolTest} via
 * tasks/P8/P8-06-propose-frame-tool.md line 47 ({@code -Dtest='McpProposeFrameToolTest,...'}) and
 * {@code python tools/task.py test P8-06}; Glob found McpProposalPocTest / McpProposalReadToolsTest,
 * no McpProposeFrameToolTest; JDBC reads change_proposal columns status, claimed_at, failure_code
 * (no writes of data files); user asked 完成P8-06-propose-frame-tool.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@TestPropertySource(
        properties = {
            "wp.data-dir=${java.io.tmpdir}/webprotege-rebuild-p8-06",
            "wp.bootstrap.admin.username=admin",
            "wp.bootstrap.admin.password=admin-password",
            "wp.bootstrap.admin.email=admin@example.com",
            "wp.cors.allowed-origins=http://127.0.0.1:5173",
            "server.shutdown=immediate"
        })
class McpProposeFrameToolTest {

    private static final String ADMIN_PASSWORD = "admin-password";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String THING = OWLRDFVocabulary.OWL_THING.getIRI().toString();

    private static final String TOP_OBJECT =
            OWLRDFVocabulary.OWL_TOP_OBJECT_PROPERTY.getIRI().toString();

    private static final String TOP_DATA =
            OWLRDFVocabulary.OWL_TOP_DATA_PROPERTY.getIRI().toString();

    private static final String LABEL = OWLRDFVocabulary.RDFS_LABEL.getIRI().toString();

    private static final String COMMENT = OWLRDFVocabulary.RDFS_COMMENT.getIRI().toString();

    private static final String XSD_STRING = OWL2Datatype.XSD_STRING.getIRI().toString();

    private final JsonMapper json = JsonMapper.builder().build();

    private final List<AutoCloseable> open = new ArrayList<>();

    private final JdbcClient jdbc;

    @LocalServerPort
    private int port;

    McpProposeFrameToolTest(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @AfterEach
    void closeClients() throws Exception {
        for (AutoCloseable client : open) {
            client.close();
        }
        open.clear();
    }

    @ParameterizedTest
    @CsvSource({
        "CLASS,class,frames/class",
        "OBJECT_PROPERTY,object-property,frames/object-property",
        "DATA_PROPERTY,data-property,frames/data-property",
        "ANNOTATION_PROPERTY,annotation-property,frames/annotation-property",
        "NAMED_INDIVIDUAL,named-individual,frames/individual"
    })
    void viewer_can_propose_frame_update_and_editor_approval_applies_it(
            String owlType, String mcpType, String framePath) throws Exception {
        Fixture fx = fixture();
        Created entity = createEntity(fx, owlType);
        JsonNode from = fx.editor.get("/api/projects/" + fx.projectId + "/" + framePath, Map.of("iri", entity.iri()));
        ObjectNode to = withComment(copy(from));
        long headBefore = head(fx.editor, fx.projectId);

        JsonNode proposed = propose(fx.viewerKey, fx.projectId, mcpType, from, to);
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
        JsonNode stored = fx.editor.get("/api/projects/" + fx.projectId + "/" + framePath, Map.of("iri", entity.iri()));
        assertThat(lexicals(stored.path("annotations"))).contains("mcp-note");
    }

    @Test
    void stale_from_fails_with_frame_changed_and_leaves_head() throws Exception {
        Fixture fx = fixture();
        Created entity = createEntity(fx, "CLASS");
        JsonNode from = fx.editor.get("/api/projects/" + fx.projectId + "/frames/class", Map.of("iri", entity.iri()));
        ObjectNode proposedTo = withComment(copy(from));
        UUID proposalId = UUID.fromString(propose(fx.viewerKey, fx.projectId, "class", from, proposedTo)
                .path("result")
                .path("proposalId")
                .asString());

        ObjectNode editorTo = copy(from);
        rewriteLabel(editorTo, "栈板");
        fx.editor.json(
                HttpMethod.PUT,
                "/api/projects/" + fx.projectId + "/frames/class",
                200,
                Map.of("from", from, "to", editorTo));
        long headAfterEdit = head(fx.editor, fx.projectId);

        HttpExchange conflict = fx.editor.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                MediaType.APPLICATION_JSON,
                expectedHead(fx.editor, fx.projectId));
        assertThat(conflict.status()).isEqualTo(409);
        assertThat(json.readTree(conflict.body()).path("code").asString()).isEqualTo("FRAME_CHANGED");
        ChangeProposalRow row = load(proposalId);
        assertThat(row.status()).isEqualTo(ProposalStatus.FAILED.name());
        assertThat(row.failureCode()).isEqualTo("FRAME_CHANGED");
        assertThat(head(fx.editor, fx.projectId)).isEqualTo(headAfterEdit);
    }

    @Test
    void mismatched_subjects_are_validation_failed_and_insert_nothing() throws Exception {
        Fixture fx = fixture();
        Created entity = createEntity(fx, "CLASS");
        JsonNode from = fx.editor.get("/api/projects/" + fx.projectId + "/frames/class", Map.of("iri", entity.iri()));
        ObjectNode to = copy(from);
        ((ObjectNode) to.get("subject")).put("iri", "http://example.org/other-class");
        long before = countProposals();

        try (McpSyncClient client = mcpClient(fx.viewerKey)) {
            client.initialize();
            CallToolResult result = client.callTool(CallToolRequest.builder("propose_update_entity_frame")
                    .arguments(Map.of(
                            "projectId", fx.projectId, "entityType", "class", "from", asMap(from), "to", asMap(to)))
                    .build());
            assertThat(result.isError()).isTrue();
            assertThat(readToolJson(result).path("code").asString()).isEqualTo("VALIDATION_FAILED");
        }
        assertThat(countProposals()).isEqualTo(before);
    }

    @Test
    void viewer_approve_is_forbidden_and_never_claims() throws Exception {
        Fixture fx = fixture();
        Created entity = createEntity(fx, "CLASS");
        JsonNode from = fx.editor.get("/api/projects/" + fx.projectId + "/frames/class", Map.of("iri", entity.iri()));
        UUID proposalId = UUID.fromString(propose(fx.viewerKey, fx.projectId, "class", from, withComment(copy(from)))
                .path("result")
                .path("proposalId")
                .asString());

        HttpExchange denied = fx.viewer.exchange(
                HttpMethod.POST,
                "/api/projects/" + fx.projectId + "/proposals/" + proposalId + "/approve",
                MediaType.APPLICATION_JSON,
                expectedHead(fx.viewer, fx.projectId));
        assertThat(denied.status()).isEqualTo(403);
        ChangeProposalRow row = load(proposalId);
        assertThat(row.status()).isEqualTo(ProposalStatus.PENDING.name());
        assertThat(row.claimedAt()).isNull();
    }

    @Test
    void summary_counts_parent_annotation_and_label_changes() throws Exception {
        Fixture fx = fixture();
        Created pallet = createEntity(fx, "CLASS");
        Created zone = createNamed(fx, "CLASS", "Zone", List.of(THING));
        Created bay = createNamed(fx, "CLASS", "Bay", List.of(THING));
        JsonNode original =
                fx.editor.get("/api/projects/" + fx.projectId + "/frames/class", Map.of("iri", pallet.iri()));
        ObjectNode withNote = withComment(copy(original));
        fx.editor.json(
                HttpMethod.PUT,
                "/api/projects/" + fx.projectId + "/frames/class",
                200,
                Map.of("from", original, "to", withNote));
        JsonNode from = fx.editor.get("/api/projects/" + fx.projectId + "/frames/class", Map.of("iri", pallet.iri()));
        ObjectNode to = copy(from);
        ((ArrayNode) to.get("parents")).add(asObject(zone.iri(), "CLASS", "Zone"));
        ((ArrayNode) to.get("parents")).add(asObject(bay.iri(), "CLASS", "Bay"));
        removeComment(to);
        rewriteLabel(to, "栈板");

        JsonNode proposed = propose(fx.viewerKey, fx.projectId, "class", from, to);
        String summary = proposed.path("result").path("summary").asString();
        assertThat(summary).isEqualTo("修改类「" + pallet.name() + "」（" + pallet.iri() + "）：新增父类 2 个，删除注解 1 个，修改标签 1 个");
        assertThat(summary).doesNotContain("{");
    }

    private Created createEntity(Fixture fx, String owlType) {
        return switch (owlType) {
            case "CLASS" -> createNamed(fx, owlType, "Pallet", List.of(THING));
            case "OBJECT_PROPERTY" -> createNamed(fx, owlType, "hasPart", List.of(TOP_OBJECT));
            case "DATA_PROPERTY" -> createNamed(fx, owlType, "code", List.of(TOP_DATA));
            case "ANNOTATION_PROPERTY" -> createNamed(fx, owlType, "altLabel", List.of());
            case "NAMED_INDIVIDUAL" -> {
                Created type = createNamed(fx, "CLASS", "Container", List.of(THING));
                yield createNamed(fx, owlType, "box", List.of(type.iri()));
            }
            default -> throw new IllegalArgumentException(owlType);
        };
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

    private JsonNode propose(String apiKey, String projectId, String entityType, JsonNode from, JsonNode to)
            throws Exception {
        try (McpSyncClient client = mcpClient(apiKey)) {
            client.initialize();
            CallToolResult result = client.callTool(CallToolRequest.builder("propose_update_entity_frame")
                    .arguments(Map.of(
                            "projectId", projectId, "entityType", entityType, "from", asMap(from), "to", asMap(to)))
                    .build());
            assertThat(result.isError()).as(String.valueOf(result)).isNotEqualTo(Boolean.TRUE);
            return readToolJson(result);
        }
    }

    private ObjectNode withComment(ObjectNode frame) {
        ArrayNode annotations = (ArrayNode) frame.get("annotations");
        annotations.add(commentNode());
        return frame;
    }

    private ObjectNode commentNode() {
        ObjectNode property = asObject(COMMENT, "ANNOTATION_PROPERTY", "rdfs:comment");
        ObjectNode value = json.createObjectNode();
        value.put("type", "literal");
        value.put("lexical", "mcp-note");
        value.put("datatype", XSD_STRING);
        ObjectNode annotation = json.createObjectNode();
        annotation.set("property", property);
        annotation.set("value", value);
        return annotation;
    }

    private static void removeComment(ObjectNode frame) {
        ArrayNode annotations = (ArrayNode) frame.get("annotations");
        for (int i = annotations.size() - 1; i >= 0; i--) {
            if (COMMENT.equals(annotations.get(i).path("property").path("iri").asString())) {
                annotations.remove(i);
            }
        }
    }

    private static void rewriteLabel(ObjectNode frame, String lexical) {
        for (JsonNode annotation : frame.path("annotations")) {
            if (LABEL.equals(annotation.path("property").path("iri").asString())) {
                ((ObjectNode) annotation.path("value")).put("lexical", lexical);
                return;
            }
        }
        throw new AssertionError("missing label");
    }

    private ObjectNode asObject(String iri, String type, String name) {
        ObjectNode node = json.createObjectNode();
        node.put("iri", iri);
        node.put("entityType", type);
        node.put("displayName", name);
        node.put("hasChildren", false);
        node.put("deprecated", false);
        return node;
    }

    private Map<String, Object> asMap(JsonNode node) {
        return json.convertValue(node, Map.class);
    }

    private ObjectNode copy(JsonNode node) {
        return (ObjectNode) json.readTree(json.writeValueAsString(node));
    }

    private static List<String> lexicals(JsonNode annotations) {
        List<String> values = new ArrayList<>();
        annotations.forEach(
                node -> values.add(node.path("value").path("lexical").asString()));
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
                createProject(admin, "P8-06 " + UUID.randomUUID().toString().substring(0, 8));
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
        return new Fixture(projectId, editorId, viewer, editor, issueApiKey(viewer, "viewer-key"));
    }

    private String createProject(Api api, String name) {
        JsonNode created =
                api.json(HttpMethod.POST, "/api/projects", 201, Map.of("name", name, "description", "p8-06"));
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
                    : McpProposeFrameToolTest.this.json.writeValueAsString(body);
            HttpExchange response = exchange(method, path, contentType, payload);
            assertThat(response.status()).as(response.body()).isEqualTo(status);
            if (response.body() == null || response.body().isBlank()) {
                return McpProposeFrameToolTest.this.json.missingNode();
            }
            return McpProposeFrameToolTest.this.json.readTree(response.body());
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
                        return McpProposeFrameToolTest.this.json.readTree(body);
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

    private record Fixture(String projectId, String editorId, Api viewer, Api editor, String viewerKey) {}

    private record HttpExchange(int status, String body) {}

    private record ChangeProposalRow(String status, java.sql.Timestamp claimedAt, String failureCode) {}

    private record Created(String iri, String name) {}
}
