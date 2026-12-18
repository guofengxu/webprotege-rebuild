package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.UserService;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;

/**
 * BS-27. POST Manchester Frame check returns unchanged / changed / error without writing a revision.
 *
 * <p>GateGuard facts: called by Surefire as {@code BS27_ManchesterFrameCheckApiTest} from
 * {@code tasks/P7/P7-05-manchester-frame-read-api.md} line 51; Glob found none; no data files; user
 * asked {@code 完成P7-05-manchester-frame-read-api}.
 */
@DatabaseTest
@AutoConfigureMockMvc
class BS27_ManchesterFrameCheckApiTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private final MockMvc mockMvc;

    private final JsonMapper json;

    private final UserService users;

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);

    BS27_ManchesterFrameCheckApiTest(MockMvc mockMvc, JsonMapper json, UserService users) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
    }

    @Test
    void check_reports_unchanged_changed_and_syntax_error() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        createEntity(owner, projectId, "CLASS", "Bin");
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", tray));
        String text = current.path("text").asString();
        long head = current.path("revision").asLong();

        JsonNode unchanged = readOk(check(owner, projectId, "CLASS", tray, Map.of("to", text)));
        assertThat(unchanged.path("result").asString()).isEqualTo("UNCHANGED");
        assertThat(unchanged.path("error").isMissingNode()
                        || unchanged.path("error").isNull())
                .isTrue();
        assertThat(unchanged.path("foreignAxiom").isMissingNode()
                        || unchanged.path("foreignAxiom").isNull())
                .isTrue();

        String changedText = text.contains("SubClassOf:") ? text : text.strip() + "\nSubClassOf: Bin\n";
        if (changedText.equals(text)) {
            changedText = text.strip() + "\nSubClassOf: owl:Thing\n";
        }
        JsonNode changed = readOk(check(owner, projectId, "CLASS", tray, Map.of("to", changedText)));
        assertThat(changed.path("result").asString()).isEqualTo("CHANGED");

        String invalid = "Class: Tray\nSubClassOf:\n      Zzz\n";
        JsonNode error = readOk(check(owner, projectId, "CLASS", tray, Map.of("to", invalid)));
        assertThat(error.path("result").asString()).isEqualTo("ERROR");
        assertThat(error.path("foreignAxiom").isMissingNode()
                        || error.path("foreignAxiom").isNull())
                .isTrue();
        JsonNode details = error.path("error");
        assertThat(details.isObject()).isTrue();
        assertThat(details.path("line").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(details.path("column").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(details.path("offset").asInt()).isGreaterThanOrEqualTo(0);
        List<String> expected = texts(details.path("expectedEntityTypes"));
        assertThat(expected).isNotEmpty();
        assertThat(expected).allMatch(type -> type.equals(type.toUpperCase()) && !type.contains(" "));
        assertThat(expected).contains("CLASS");

        JsonNode after = readOk(getManchester(owner, projectId, "CLASS", tray));
        assertThat(after.path("revision").asLong()).isEqualTo(head);
        assertThat(after.path("text").asString()).isEqualTo(text);
    }

    @Test
    void foreign_axiom_is_error_without_a_syntax_error() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        createEntity(owner, projectId, "CLASS", "Bin");
        String text = readOk(getManchester(owner, projectId, "CLASS", tray))
                .path("text")
                .asString();
        String to = text.strip() + "\nClass: Bin\nSubClassOf: owl:Thing\n";

        JsonNode body = readOk(check(owner, projectId, "CLASS", tray, Map.of("to", to)));
        assertThat(body.path("result").asString()).isEqualTo("ERROR");
        assertThat(body.path("error").isMissingNode() || body.path("error").isNull())
                .isTrue();
        assertThat(body.path("foreignAxiom").asString()).isNotBlank();
    }

    @Test
    void request_layer_rejects_overlong_text_and_invalid_fresh_entities() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String tray = createEntity(owner, projectId, "CLASS", "Tray");
        String text = readOk(getManchester(owner, projectId, "CLASS", tray))
                .path("text")
                .asString();
        long head = readOk(getManchester(owner, projectId, "CLASS", tray))
                .path("revision")
                .asLong();

        Map<String, Object> tooLong = new LinkedHashMap<>();
        tooLong.put("to", "x".repeat(200_001));
        MvcResult overlong = check(owner, projectId, "CLASS", tray, tooLong);
        assertThat(overlong.getResponse().getStatus()).isEqualTo(400);
        assertThat(read(overlong).path("code").asString()).isEqualTo("VALIDATION_FAILED");

        Map<String, Object> duplicate = new LinkedHashMap<>();
        duplicate.put("to", text);
        duplicate.put(
                "freshEntities",
                List.of(
                        Map.of("name", "Pallet", "entityType", "CLASS"),
                        Map.of("name", "Pallet", "entityType", "NAMED_INDIVIDUAL")));
        MvcResult dup = check(owner, projectId, "CLASS", tray, duplicate);
        assertThat(dup.getResponse().getStatus()).isEqualTo(400);
        assertThat(read(dup).path("code").asString()).isEqualTo("VALIDATION_FAILED");

        Map<String, Object> datatype = new LinkedHashMap<>();
        datatype.put("to", text);
        datatype.put("freshEntities", List.of(Map.of("name", "Code", "entityType", "DATATYPE")));
        MvcResult type = check(owner, projectId, "CLASS", tray, datatype);
        assertThat(type.getResponse().getStatus()).isEqualTo(400);
        assertThat(read(type).path("code").asString()).isEqualTo("VALIDATION_FAILED");

        Map<String, Object> nullFresh = new LinkedHashMap<>();
        nullFresh.put("to", text);
        List<Object> nullEntry = new ArrayList<>();
        nullEntry.add(null);
        nullFresh.put("freshEntities", nullEntry);
        MvcResult missing = check(owner, projectId, "CLASS", tray, nullFresh);
        assertThat(missing.getResponse().getStatus()).isEqualTo(400);
        assertThat(read(missing).path("code").asString()).isEqualTo("VALIDATION_FAILED");

        JsonNode after = readOk(getManchester(owner, projectId, "CLASS", tray));
        assertThat(after.path("revision").asLong()).isEqualTo(head);
    }

    private MvcResult check(SignedIn user, ProjectId projectId, String type, String iri, Object body) throws Exception {
        return send(
                user,
                post("/api/projects/{id}/frames/manchester/check", projectId.toString())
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
        String userId = "p705-check-" + suffix;
        users.create(userId, userId, userId + "@example.com", PASSWORD, List.of("PROJECT_CREATOR"));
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
        MvcResult created = postJson(user, "/api/projects", new CreateProject("Manchester", "Check", null));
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

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }

    private record SignedIn(String userId, MockHttpSession session, Cookie csrf) {}

    private record Login(String username, String password) {}

    private record CreateProject(String name, String description, String ontologyIri) {}
}
