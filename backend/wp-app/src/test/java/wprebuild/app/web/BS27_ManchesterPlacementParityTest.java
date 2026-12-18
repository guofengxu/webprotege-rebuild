package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import wprebuild.app.access.UserService;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.change.RemoveAxiom;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.runtime.ChangeContext;
import wprebuild.kernel.runtime.ChangeListGenerator;
import wprebuild.kernel.runtime.GeneratedChanges;

/**
 * BS-27. Adding the same SubClassOf via UpdateClassFrame and Manchester save lands in the same
 * ontology for each AxiomPlacement branch.
 *
 * <p>GateGuard facts: called by Surefire as {@code BS27_ManchesterPlacementParityTest} from
 * {@code tasks/P7/P7-06-manchester-frame-save-api.md} line 53; Glob found ClassFrameUpdateTest and
 * AxiomPlacement.java, no existing placement-parity test; no data files; user asked
 * {@code 完成任务卡 P7-06-manchester-frame-save-api}.
 */
@DatabaseTest
@AutoConfigureMockMvc
class BS27_ManchesterPlacementParityTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String LABEL = "http://www.w3.org/2000/01/rdf-schema#label";

    private static final OWLDataFactory DATA = OWLManager.getOWLDataFactory();

    private final MockMvc mockMvc;

    private final JsonMapper json;

    private final UserService users;

    private final ProjectRuntimeRegistry registry;

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);

    BS27_ManchesterPlacementParityTest(
            MockMvc mockMvc, JsonMapper json, UserService users, ProjectRuntimeRegistry registry) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.registry = registry;
    }

    @Test
    void placement_matches_when_removal_touches_one_ontology() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String child = createEntity(owner, projectId, "CLASS", "Child", List.of());
        String oldParent = createEntity(owner, projectId, "CLASS", "OldParent", List.of());
        String newParent = createEntity(owner, projectId, "CLASS", "NewParent", List.of());
        declareOntology(projectId, owner.userId(), 2);
        OWLAxiom oldAxiom = subclass(child, oldParent);
        apply(projectId, owner.userId(), List.of(new AddAxiom(OntologyKey.of(1), oldAxiom)), "seed old parent");
        apply(
                projectId,
                owner.userId(),
                List.of(new RemoveAxiom(OntologyKey.of(1), oldAxiom), new AddAxiom(OntologyKey.of(2), oldAxiom)),
                "move old parent to o2");

        OntologyKey viaFrame =
                addParentViaClassFrame(owner, projectId, child, oldParent, "OldParent", newParent, "NewParent");
        revertLatest(owner, projectId);
        OntologyKey viaManchester =
                addParentViaManchester(owner, projectId, child, "OldParent", "NewParent", subclass(child, newParent));
        assertThat(viaManchester).isEqualTo(viaFrame).isEqualTo(OntologyKey.of(2));
    }

    @Test
    void placement_matches_when_first_ontology_holds_frame_axioms() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        String child = createEntity(owner, projectId, "CLASS", "Child", List.of());
        String parent = createEntity(owner, projectId, "CLASS", "Parent", List.of());
        declareOntology(projectId, owner.userId(), 2);

        OntologyKey viaFrame = addParentViaClassFrame(owner, projectId, child, null, null, parent, "Parent");
        revertLatest(owner, projectId);
        OntologyKey viaManchester =
                addParentViaManchester(owner, projectId, child, null, "Parent", subclass(child, parent));
        assertThat(viaManchester).isEqualTo(viaFrame).isEqualTo(OntologyKey.of(1));
    }

    @Test
    void placement_matches_when_falling_back_to_the_target_ontology() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        declareOntology(projectId, owner.userId(), 2);
        putTarget(owner, projectId, "o2");
        String parent = createEntity(owner, projectId, "CLASS", "Parent", List.of());
        String child = plantBareClass(projectId, owner.userId(), "http://example.org/bare#Child");

        OntologyKey viaFrame = addParentViaClassFrame(owner, projectId, child, null, null, parent, "Parent");
        revertLatest(owner, projectId);
        OntologyKey viaManchester =
                addParentViaManchester(owner, projectId, child, null, "Parent", subclass(child, parent));
        assertThat(viaManchester).isEqualTo(viaFrame).isEqualTo(OntologyKey.of(2));
    }

    @Test
    void placement_matches_when_the_target_ontology_is_missing() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = project(owner);
        declareOntology(projectId, owner.userId(), 2);
        String parent = createEntity(owner, projectId, "CLASS", "Parent", List.of());
        putTarget(owner, projectId, "o9");
        String child = plantBareClass(projectId, owner.userId(), "http://example.org/bare#Child");

        OntologyKey viaFrame = addParentViaClassFrame(owner, projectId, child, null, null, parent, "Parent");
        revertLatest(owner, projectId);
        OntologyKey viaManchester =
                addParentViaManchester(owner, projectId, child, null, "Parent", subclass(child, parent));
        assertThat(viaManchester).isEqualTo(viaFrame).isEqualTo(OntologyKey.of(1));
    }

    private OntologyKey addParentViaClassFrame(
            SignedIn owner,
            ProjectId projectId,
            String child,
            String oldParentIri,
            String oldParentName,
            String newParentIri,
            String newParentName)
            throws Exception {
        JsonNode from = readOk(getClassFrame(owner, projectId, child));
        ObjectNode to = copy(from);
        ArrayNode parents = (ArrayNode) to.get("parents");
        if (oldParentIri != null) {
            for (int i = parents.size() - 1; i >= 0; i--) {
                if (oldParentIri.equals(parents.get(i).path("iri").asString())
                        || oldParentName.equals(
                                parents.get(i).path("displayName").asString())) {
                    parents.remove(i);
                }
            }
        }
        parents.add(classNode(newParentIri, newParentName));
        JsonNode body = readOk(putClassFrame(owner, projectId, from, to));
        assertThat(body.path("revision").asLong()).isPositive();
        return destination(projectId, subclass(child, newParentIri));
    }

    private OntologyKey addParentViaManchester(
            SignedIn owner,
            ProjectId projectId,
            String child,
            String oldParentName,
            String newParentName,
            OWLAxiom added)
            throws Exception {
        JsonNode current = readOk(getManchester(owner, projectId, "CLASS", child));
        String from = current.path("text").asString();
        String to = from;
        if (oldParentName != null) {
            to = to.replace(oldParentName, newParentName);
        } else {
            to = withSubclass(from, newParentName);
        }
        JsonNode body = readOk(putManchester(owner, projectId, "CLASS", child, Map.of("from", from, "to", to)));
        assertThat(body.path("revision").asLong()).isPositive();
        return destination(projectId, added);
    }

    private OntologyKey destination(ProjectId projectId, OWLAxiom axiom) {
        var handle = registry.get(projectId);
        return handle.gate().read(() -> {
            List<OntologyKey> keys = handle.runtime().ontologies().keys().stream()
                    .sorted(Comparator.comparingInt(
                            key -> Integer.parseInt(key.value().substring(1))))
                    .toList();
            List<OntologyKey> hits = new ArrayList<>();
            for (OntologyKey key : keys) {
                if (handle.runtime().ontologies().containsAxiom(key, axiom)) {
                    hits.add(key);
                }
            }
            assertThat(hits).as("added axiom %s", axiom).hasSize(1);
            return hits.getFirst();
        });
    }

    private void revertLatest(SignedIn owner, ProjectId projectId) throws Exception {
        long head = registry.get(projectId).runtime().head().value();
        MvcResult reverted = postJson(owner, "/api/projects/" + projectId + "/revisions/" + head + "/revert", Map.of());
        assertThat(reverted.getResponse().getStatus())
                .as(reverted.getResponse().getContentAsString())
                .isEqualTo(200);
    }

    private void putTarget(SignedIn owner, ProjectId projectId, String target) throws Exception {
        MvcResult result =
                putJson(owner, "/api/projects/" + projectId + "/settings/new-entity", json.readTree("""
                        {"iriPrefix":"http://www.example.org/","kit":{"type":"UUID"},\
                        "labelProperty":"%s","defaultLang":"","targetOntology":"%s"}
                        """.formatted(
                                LABEL, target)));
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
    }

    private String plantBareClass(ProjectId projectId, String userId, String iri) {
        OWLClass cls = DATA.getOWLClass(IRI.create(iri));
        apply(
                projectId,
                userId,
                List.of(new AddAxiom(OntologyKey.of(1), DATA.getOWLDeclarationAxiom(cls))),
                "bare class");
        return iri;
    }

    private void declareOntology(ProjectId projectId, String userId, int n) {
        apply(
                projectId,
                userId,
                List.of(new DeclareOntology(OntologyKey.of(n), Optional.empty(), Optional.empty())),
                "declare o" + n);
    }

    private void apply(ProjectId projectId, String userId, List<OntologyChange> changes, String description) {
        registry.get(projectId).pipeline().apply(new UserId(userId), new ChangeListGenerator<String>() {
            @Override
            public GeneratedChanges<String> generate(ChangeContext context) {
                return new GeneratedChanges<>(changes, "ok");
            }

            @Override
            public String describe(GeneratedChanges<String> generated, List<OntologyChange> effective) {
                return description;
            }
        });
    }

    private static OWLAxiom subclass(String childIri, String parentIri) {
        return DATA.getOWLSubClassOfAxiom(
                DATA.getOWLClass(IRI.create(childIri)), DATA.getOWLClass(IRI.create(parentIri)));
    }

    private static String withSubclass(String text, String parentName) {
        if (text.contains("SubClassOf:")) {
            return text.strip() + "\n        " + parentName + "\n";
        }
        return text.strip() + "\nSubClassOf:\n        " + parentName + "\n";
    }

    private ObjectNode classNode(String iri, String name) {
        ObjectNode node = json.createObjectNode();
        node.put("iri", iri);
        node.put("entityType", "CLASS");
        node.put("displayName", name);
        node.put("hasChildren", false);
        node.put("deprecated", false);
        return node;
    }

    private ObjectNode copy(JsonNode node) throws Exception {
        return (ObjectNode) json.readTree(json.writeValueAsString(node));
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

    private MvcResult putClassFrame(SignedIn user, ProjectId projectId, JsonNode from, JsonNode to) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", from);
        body.put("to", to);
        return send(
                user,
                put("/api/projects/{id}/frames/class", projectId.toString())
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

    private MvcResult getClassFrame(SignedIn user, ProjectId projectId, String iri) throws Exception {
        return send(
                user,
                get("/api/projects/{id}/frames/class", projectId.toString()).param("iri", iri));
    }

    private String createEntity(SignedIn owner, ProjectId projectId, String type, String name, List<String> parents)
            throws Exception {
        MvcResult created = postJson(
                owner,
                "/api/projects/" + projectId + "/entities",
                Map.of("entityType", type, "names", List.of(name), "parents", parents));
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        return read(created).path("entities").get(0).path("iri").asString();
    }

    private SignedIn owner() throws Exception {
        String userId = "p706-place-" + suffix;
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
        MvcResult created = postJson(user, "/api/projects", new CreateProject("Manchester", "Place", null));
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

    private MvcResult putJson(SignedIn user, String path, Object body) throws Exception {
        return send(user, put(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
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
