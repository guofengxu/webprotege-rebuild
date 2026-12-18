package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.AccessService;
import wprebuild.app.access.Action;
import wprebuild.app.access.JdbcRoleAssignmentRepository;
import wprebuild.app.access.ProjectRole;
import wprebuild.app.access.UserService;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.revision.Revision;
import wprebuild.kernel.revision.RevisionLog;

/**
 * BS-28. PUT Manchester Frame writes a revision, rejects stale from, and maps syntax / foreign /
 * validation failures.
 *
 * <p>GateGuard facts: called by Surefire as {@code BS28_ManchesterFrameSaveApiTest} from
 * {@code tasks/P7/P7-06-manchester-frame-save-api.md}; Glob found BS25_ManchesterFrameReadApiTest
 * and BS27_ManchesterFrameCheckApiTest; no data files; user asked
 * {@code 完成任务卡 P7-06-manchester-frame-save-api}.
 */
@DatabaseTest
@AutoConfigureMockMvc
class BS28_ManchesterFrameSaveApiTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private final MockMvc mockMvc;

    private final JsonMapper json;

    private final UserService users;

    private final JdbcRoleAssignmentRepository roles;

    private final RevisionLog revisions;

    private final ProjectRuntimeRegistry registry;

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);

    @MockitoSpyBean
    private AccessService access;

    BS28_ManchesterFrameSaveApiTest(
            MockMvc mockMvc,
            JsonMapper json,
            UserService users,
            JdbcRoleAssignmentRepository roles,
            RevisionLog revisions,
            ProjectRuntimeRegistry registry) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.roles = roles;
        this.revisions = revisions;
        this.registry = registry;
    }

    @Test
    void subclass_edit_writes_a_revision_and_returns_within_the_timeout() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        createEntity(owner, projectId, "CLASS", "Bin");
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", tray));
        String from = current.path("text").asString();
        long head = current.path("revision").asLong();
        String to = withSubclass(from, "Bin");

        MvcResult saved = assertTimeout(
                Duration.ofSeconds(8), () -> putManchester(owner, projectId, "CLASS", tray, body(from, to)));
        JsonNode body = readOk(saved);
        assertThat(body.path("text").asString()).contains("Bin");
        assertThat(body.path("revision").asLong()).isGreaterThan(head);
        assertThat(body.path("subject").path("iri").asString()).isEqualTo(tray);
        assertThat(body.path("tooLarge").asBoolean()).isFalse();

        Revision revision = revisions
                .get(projectId, RevisionNumber.of(body.path("revision").asLong()))
                .orElseThrow();
        assertThat(revision.description()).isEqualTo("Edited description of Tray.");

        JsonNode events = readOk(poll(owner, projectId, head));
        assertThat(events.toString()).contains("EntityFrameChanged");
        assertThat(events.toString()).contains(tray);
    }

    @Test
    void commit_message_is_appended_to_the_revision_description() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        createEntity(owner, projectId, "CLASS", "Bin");
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", tray));
        String from = current.path("text").asString();
        Map<String, Object> request = body(from, withSubclass(from, "Bin"));
        request.put("message", "clarified the parent");

        JsonNode body = readOk(putManchester(owner, projectId, "CLASS", tray, request));
        Revision revision = revisions
                .get(projectId, RevisionNumber.of(body.path("revision").asLong()))
                .orElseThrow();
        assertThat(revision.description()).isEqualTo("Edited description of Tray.\nclarified the parent");
    }

    @Test
    void unchanged_save_does_not_write_a_revision() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", tray));
        String from = current.path("text").asString();
        long head = current.path("revision").asLong();

        JsonNode body = readOk(putManchester(owner, projectId, "CLASS", tray, body(from, from)));
        assertThat(body.path("revision").asLong()).isEqualTo(head);
        assertThat(body.path("text").asString()).isEqualTo(from);
        assertThat(revisions.get(projectId, RevisionNumber.of(head).next())).isEmpty();
    }

    @Test
    void stale_from_is_a_conflict_and_leaves_head_unchanged() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        createEntity(owner, projectId, "CLASS", "Bin");
        createEntity(owner, projectId, "CLASS", "Crate");
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", tray));
        String from = current.path("text").asString();
        long head = current.path("revision").asLong();

        readOk(putManchester(owner, projectId, "CLASS", tray, body(from, withSubclass(from, "Bin"))));
        long afterFirst = registry.get(projectId).runtime().head().value();

        MvcResult conflict = putManchester(owner, projectId, "CLASS", tray, body(from, withSubclass(from, "Crate")));
        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
        assertThat(read(conflict).path("code").asString()).isEqualTo("FRAME_CHANGED");
        assertThat(registry.get(projectId).runtime().head().value()).isEqualTo(afterFirst);
        assertThat(afterFirst).isGreaterThan(head);
    }

    @Test
    void syntax_error_is_bad_request_with_line_and_column() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", tray));
        String from = current.path("text").asString();
        long head = current.path("revision").asLong();

        MvcResult result =
                putManchester(owner, projectId, "CLASS", tray, body(from, "Class: Tray\nSubClassOf:\n      Zzz\n"));
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        JsonNode problem = read(result);
        assertThat(problem.path("code").asString()).isEqualTo("MANCHESTER_SYNTAX_ERROR");
        assertThat(problem.path("line").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(problem.path("column").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(problem.path("offset").asInt()).isGreaterThanOrEqualTo(0);
        assertThat(registry.get(projectId).runtime().head().value()).isEqualTo(head);
    }

    @Test
    void foreign_axiom_is_bad_request_without_writing_a_revision() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        createEntity(owner, projectId, "CLASS", "Bin");
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", tray));
        String from = current.path("text").asString();
        long head = current.path("revision").asLong();
        String to = from.strip() + "\nClass: Bin\nSubClassOf: owl:Thing\n";

        MvcResult result = putManchester(owner, projectId, "CLASS", tray, body(from, to));
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        JsonNode problem = read(result);
        assertThat(problem.path("code").asString()).isEqualTo("MANCHESTER_FOREIGN_AXIOM");
        assertThat(problem.path("foreignAxiom").asString()).isNotBlank();
        assertThat(registry.get(projectId).runtime().head().value()).isEqualTo(head);
    }

    @Test
    void request_layer_rejects_overlong_fields_and_duplicate_fresh_entities() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", tray));
        String from = current.path("text").asString();
        long head = current.path("revision").asLong();

        Map<String, Object> tooLongFrom = body("x".repeat(200_001), from);
        assertValidationFailed(putManchester(owner, projectId, "CLASS", tray, tooLongFrom));

        Map<String, Object> tooLongTo = body(from, "x".repeat(200_001));
        assertValidationFailed(putManchester(owner, projectId, "CLASS", tray, tooLongTo));

        Map<String, Object> tooLongMessage = body(from, from);
        tooLongMessage.put("message", "m".repeat(1001));
        assertValidationFailed(putManchester(owner, projectId, "CLASS", tray, tooLongMessage));

        Map<String, Object> duplicate = body(from, from);
        duplicate.put(
                "freshEntities",
                List.of(
                        Map.of("name", "Pallet", "entityType", "CLASS"),
                        Map.of("name", "Pallet", "entityType", "NAMED_INDIVIDUAL")));
        assertValidationFailed(putManchester(owner, projectId, "CLASS", tray, duplicate));

        assertThat(registry.get(projectId).runtime().head().value()).isEqualTo(head);
    }

    @Test
    void fresh_entity_is_minted_and_appears_by_its_supplied_name() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", tray));
        String from = current.path("text").asString();
        Map<String, Object> request = body(from, withSubclass(from, "Pallet"));
        request.put("freshEntities", List.of(Map.of("name", "Pallet", "entityType", "CLASS")));

        JsonNode body = readOk(putManchester(owner, projectId, "CLASS", tray, request));
        assertThat(body.path("text").asString()).contains("Pallet");
        assertThat(body.path("text").asString()).doesNotContain("FreshEntityIri");
        assertThat(body.path("revision").asLong())
                .isGreaterThan(current.path("revision").asLong());
    }

    @Test
    void viewer_without_edit_permission_is_forbidden() throws Exception {
        SignedIn owner = owner();
        SignedIn viewer = account("viewer");
        ProjectId projectId = project(owner);
        roles.assign(projectId, new UserId(viewer.userId()), ProjectRole.CAN_VIEW);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        createEntity(owner, projectId, "CLASS", "Bin");
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", tray));
        String from = current.path("text").asString();
        long head = current.path("revision").asLong();

        MvcResult forbidden = putManchester(viewer, projectId, "CLASS", tray, body(from, withSubclass(from, "Bin")));
        assertThat(forbidden.getResponse().getStatus()).isEqualTo(403);
        assertThat(read(forbidden).path("code").asString()).isEqualTo("PERMISSION_DENIED");
        assertThat(registry.get(projectId).runtime().head().value()).isEqualTo(head);
    }

    @Test
    void missing_create_permission_is_forbidden() throws Exception {
        SignedIn owner = owner();
        SignedIn editor = account("editor");
        ProjectId projectId = project(owner);
        roles.assign(projectId, new UserId(editor.userId()), ProjectRole.CAN_EDIT);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", tray));
        String from = current.path("text").asString();
        long head = current.path("revision").asLong();
        doReturn(false).when(access).can(eq(new UserId(editor.userId())), eq(projectId), eq(Action.CREATE_CLASS));

        Map<String, Object> request = body(from, withSubclass(from, "Pallet"));
        request.put("freshEntities", List.of(Map.of("name", "Pallet", "entityType", "CLASS")));
        MvcResult denied = putManchester(editor, projectId, "CLASS", tray, request);
        assertThat(denied.getResponse().getStatus()).isEqualTo(403);
        assertThat(read(denied).path("code").asString()).isEqualTo("PERMISSION_DENIED");
        assertThat(registry.get(projectId).runtime().head().value()).isEqualTo(head);
    }

    private void assertValidationFailed(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(read(result).path("code").asString()).isEqualTo("VALIDATION_FAILED");
    }

    private static String withSubclass(String text, String parentName) {
        if (text.contains("SubClassOf:")) {
            return text.strip() + "\n        " + parentName + "\n";
        }
        return text.strip() + "\nSubClassOf:\n        " + parentName + "\n";
    }

    private static Map<String, Object> body(String from, String to) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", from);
        body.put("to", to);
        return body;
    }

    private MvcResult putManchester(SignedIn user, ProjectId projectId, String type, String iri, Object body)
            throws Exception {
        return send(
                user,
                put("/api/projects/{id}/frames/manchester", projectId.toString())
                        .param("type", type)
                        .param("iri", iri)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)));
    }

    private MvcResult getManchester(SignedIn user, ProjectId projectId, String type, String iri) throws Exception {
        return send(
                user,
                get("/api/projects/{id}/frames/manchester", projectId.toString())
                        .param("type", type)
                        .param("iri", iri));
    }

    private MvcResult poll(SignedIn user, ProjectId projectId, long after) throws Exception {
        return send(
                user,
                get("/api/projects/{id}/events/poll", projectId.toString())
                        .param("after", Long.toString(after))
                        .param("timeout", "0"));
    }

    private String createEntity(SignedIn owner, ProjectId projectId, String type, String name) throws Exception {
        MvcResult created = postJson(
                owner,
                "/api/projects/" + projectId + "/entities",
                Map.of("entityType", type, "names", List.of(name), "parents", List.of()));
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        return read(created).path("entities").get(0).path("iri").asString();
    }

    private SignedIn owner() throws Exception {
        return account("owner", "PROJECT_CREATOR");
    }

    private SignedIn account(String role, String... appRoles) throws Exception {
        String userId = "p706-" + role + "-" + suffix;
        users.create(userId, userId, userId + "@example.com", PASSWORD, List.of(appRoles));
        MockHttpSession session = new MockHttpSession();
        Cookie csrf = csrfCookie(session);
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .cookie(csrf)
                        .header(CSRF_HEADER, csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new Login(userId, PASSWORD))))
                .andReturn();
        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        Cookie csrfAfter = login.getResponse().getCookie(CSRF_COOKIE);
        return new SignedIn(userId, session, csrfAfter == null ? csrf : csrfAfter);
    }

    private ProjectId project(SignedIn user) throws Exception {
        MvcResult created = postJson(user, "/api/projects", new CreateProject("Manchester", "Save", null));
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        return ProjectId.of(read(created).path("projectId").asString());
    }

    private JsonNode readOk(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return read(result);
    }

    private MvcResult postJson(SignedIn user, String path, Object body) throws Exception {
        return send(user, post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private MvcResult send(
            SignedIn user, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
            throws Exception {
        return mockMvc.perform(request.session(user.session())
                        .cookie(user.csrf())
                        .header(CSRF_HEADER, user.csrf().getValue()))
                .andReturn();
    }

    private Cookie csrfCookie(MockHttpSession session) throws Exception {
        MvcResult primed = mockMvc.perform(get("/api/auth/me").session(session)).andReturn();
        Cookie csrf = primed.getResponse().getCookie(CSRF_COOKIE);
        assertThat(csrf).isNotNull();
        return csrf;
    }

    private JsonNode read(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private record SignedIn(String userId, MockHttpSession session, Cookie csrf) {}

    private record Login(String username, String password) {}

    private record CreateProject(String name, String description, String ontologyIri) {}
}
