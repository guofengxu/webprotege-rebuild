package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.JdbcRoleAssignmentRepository;
import wprebuild.app.access.ProjectRole;
import wprebuild.app.access.UserService;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.runtime.GeneratedChanges;

/**
 * BS-25. GET Manchester Frame returns text and head for the five first-release types.
 *
 * <p>GateGuard facts: called by Surefire as {@code BS25_ManchesterFrameReadApiTest} from
 * {@code tasks/P7/P7-05-manchester-frame-read-api.md} line 51; Glob found none; no data files; user
 * asked {@code 完成P7-05-manchester-frame-read-api}.
 */
@DatabaseTest
@AutoConfigureMockMvc
class BS25_ManchesterFrameReadApiTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final List<String> TYPES =
            List.of("CLASS", "OBJECT_PROPERTY", "DATA_PROPERTY", "ANNOTATION_PROPERTY", "NAMED_INDIVIDUAL");

    private final MockMvc mockMvc;

    private final JsonMapper json;

    private final UserService users;

    private final JdbcRoleAssignmentRepository roles;

    private final ProjectRuntimeRegistry registry;

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);

    BS25_ManchesterFrameReadApiTest(
            MockMvc mockMvc,
            JsonMapper json,
            UserService users,
            JdbcRoleAssignmentRepository roles,
            ProjectRuntimeRegistry registry) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.roles = roles;
        this.registry = registry;
    }

    @Test
    void five_types_return_text_and_head() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        for (String type : TYPES) {
            String iri = createEntity(owner, projectId, type, "Frame" + type.replace("_", ""));
            JsonNode body = readOk(getManchester(owner, projectId, type, iri));
            assertThat(body.path("subject").path("iri").asString()).isEqualTo(iri);
            assertThat(body.path("subject").path("entityType").asString()).isEqualTo(type);
            assertThat(body.path("text").asString()).isNotBlank();
            assertThat(body.path("tooLarge").asBoolean()).isFalse();
            assertThat(body.path("revision").isIntegralNumber()).isTrue();
            assertThat(body.path("revision").asLong()).isGreaterThan(0);
        }
    }

    @Test
    void too_large_is_true_when_text_exceeds_two_hundred_thousand_characters() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String iri = createEntity(owner, projectId, "CLASS", "HugeComment");
        addHugeComment(projectId, owner.userId(), iri);

        JsonNode body = readOk(getManchester(owner, projectId, "CLASS", iri));
        assertThat(body.path("text").asString().length()).isGreaterThan(200_000);
        assertThat(body.path("tooLarge").asBoolean()).isTrue();
    }

    @Test
    void datatype_is_rejected_as_validation_failed() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);

        MvcResult result = getManchester(owner, projectId, "DATATYPE", "http://www.w3.org/2001/XMLSchema#string");
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(read(result).path("code").asString()).isEqualTo("VALIDATION_FAILED");
    }

    @Test
    void unknown_entity_is_not_found() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);

        MvcResult result = getManchester(owner, projectId, "CLASS", "http://example.org/Missing");
        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(read(result).path("code").asString()).isEqualTo("ENTITY_NOT_FOUND");
    }

    @Test
    void viewer_without_project_access_is_forbidden() throws Exception {
        SignedIn owner = owner();
        SignedIn stranger = account("stranger");
        ProjectId projectId = project(owner);
        String iri = createEntity(owner, projectId, "CLASS", "Hidden");

        MvcResult result = getManchester(stranger, projectId, "CLASS", iri);
        assertThat(result.getResponse().getStatus()).isEqualTo(403);
        assertThat(read(result).path("code").asString()).isEqualTo("PERMISSION_DENIED");
    }

    @Test
    void can_view_role_is_allowed() throws Exception {
        SignedIn owner = owner();
        SignedIn viewer = account("viewer");
        ProjectId projectId = project(owner);
        roles.assign(projectId, new UserId(viewer.userId()), ProjectRole.CAN_VIEW);
        String iri = createEntity(owner, projectId, "CLASS", "Shared");

        JsonNode body = readOk(getManchester(viewer, projectId, "CLASS", iri));
        assertThat(body.path("subject").path("iri").asString()).isEqualTo(iri);
    }

    private void addHugeComment(ProjectId projectId, String userId, String iri) {
        OWLDataFactory data = OWLManager.getOWLDataFactory();
        OWLClass subject = data.getOWLClass(IRI.create(iri));
        OWLAxiom comment = data.getOWLAnnotationAssertionAxiom(
                data.getRDFSComment(), subject.getIRI(), data.getOWLLiteral("x".repeat(200_001)));
        var handle = registry.get(projectId);
        Set<OntologyKey> keys = handle.runtime().ontologies().keys();
        assertThat(keys).isNotEmpty();
        OntologyKey key = keys.iterator().next();
        List<OntologyChange> changes = new ArrayList<>();
        changes.add(new AddAxiom(key, comment));
        handle.pipeline().apply(new UserId(userId), context -> new GeneratedChanges<>(changes, "huge comment"));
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
        return account("owner", "PROJECT_CREATOR");
    }

    private SignedIn account(String role, String... appRoles) throws Exception {
        String userId = "p705-" + role + "-" + suffix;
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
        MvcResult created = postJson(user, "/api/projects", new CreateProject("Manchester", "Read", null));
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
