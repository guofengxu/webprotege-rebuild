package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotationAssertionAxiom;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.vocab.OWLRDFVocabulary;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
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
 * Entity form save API: ChangePipeline + expectedHead + pristine anchoring (P6-73 / BS-18).
 *
 * <p>GateGuard facts: called by Surefire as {@code SetEntityFormsApiTest}; Glob found none; uses
 * form / frame endpoints; user asked {@code 完成 P6-73 任务卡}.
 */
@DatabaseTest
@AutoConfigureMockMvc
class SetEntityFormsApiTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String NS = "http://example.org/forms-save#";

    private static final String THING = OWLRDFVocabulary.OWL_THING.getIRI().toString();

    private static final String COMMENT = "http://www.w3.org/2000/01/rdf-schema#comment";

    private static final String XSD_STRING = "http://www.w3.org/2001/XMLSchema#string";

    private final MockMvc mockMvc;
    private final JsonMapper json;
    private final UserService users;
    private final JdbcRoleAssignmentRepository roles;
    private final ProjectRuntimeRegistry registry;
    private final String suffix = UUID.randomUUID().toString().substring(0, 8);

    SetEntityFormsApiTest(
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
    void saves_text_change_and_matches_direct_frame_update() throws Exception {
        SignedIn owner = owner();
        ProjectId formProject = projectId(create(owner, "FormSave"));
        ProjectId frameProject = projectId(create(owner, "FrameSave"));

        String formEntity = createClass(owner, formProject, "Glycine", List.of(THING));
        String frameEntity = createClass(owner, frameProject, "Glycine", List.of(THING));
        plantComment(formProject, formEntity, "old");
        plantComment(frameProject, frameEntity, "old");

        UUID formId = UUID.randomUUID();
        UUID fieldId = UUID.randomUUID();
        Map<String, Object> descriptor = textDescriptor(formId, fieldId);
        putForm(owner, formProject, formId, descriptor, entityTypeCriteria("CLASS"));

        MvcResult loaded = getEntityForms(owner, formProject, formEntity);
        assertThat(loaded.getResponse().getStatus()).isEqualTo(200);
        JsonNode formsBody = read(loaded);
        long head = formsBody.path("head").asLong();
        JsonNode pristineForm = form(formsBody, formId.toString());

        Map<String, Object> editedForm = formPayload(formId, descriptor, fieldId, literalValue("new"));
        MvcResult saved = putEntityForms(
                owner,
                formProject,
                Map.of(
                        "entity",
                        formEntity,
                        "expectedHead",
                        head,
                        "pristine",
                        List.of(jsonToMap(pristineForm)),
                        "edited",
                        List.of(editedForm)));
        assertThat(saved.getResponse().getStatus())
                .as(saved.getResponse().getContentAsString())
                .isEqualTo(200);
        long newHead = read(saved).path("head").asLong();
        assertThat(newHead).isGreaterThan(head);
        assertThat(commentLexical(formProject, formEntity)).isEqualTo("new");

        JsonNode from = classFrame(owner, frameProject, frameEntity);
        ObjectNode to = (ObjectNode) json.readTree(json.writeValueAsString(from));
        setCommentAnnotation(to, "new");
        MvcResult frameUpdated =
                putJson(owner, "/api/projects/" + frameProject + "/frames/class", Map.of("from", from, "to", to));
        assertThat(frameUpdated.getResponse().getStatus())
                .as(frameUpdated.getResponse().getContentAsString())
                .isEqualTo(200);
        assertThat(commentLexical(frameProject, frameEntity)).isEqualTo("new");
        OWLAnnotationAssertionAxiom formComment =
                commentAxioms(formProject, formEntity).getFirst();
        OWLAnnotationAssertionAxiom frameComment =
                commentAxioms(frameProject, frameEntity).getFirst();
        assertThat(formComment.getProperty()).isEqualTo(frameComment.getProperty());
        assertThat(formComment.getValue()).isEqualTo(frameComment.getValue());
    }

    @Test
    void rejects_stale_head_and_stale_pristine_and_grid_edit() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = projectId(create(owner, "FormConflicts"));
        String entity = createClass(owner, projectId, "AminoAcid", List.of(THING));
        plantComment(projectId, entity, "actual");

        UUID formId = UUID.randomUUID();
        UUID textField = UUID.randomUUID();
        UUID gridField = UUID.randomUUID();
        Map<String, Object> descriptor = mixedDescriptor(formId, textField, gridField);
        putForm(owner, projectId, formId, descriptor, entityTypeCriteria("CLASS"));

        MvcResult loaded = getEntityForms(owner, projectId, entity);
        assertThat(loaded.getResponse().getStatus()).isEqualTo(200);
        long head = read(loaded).path("head").asLong();
        Map<String, Object> pristine =
                formPayload(formId, descriptor, textField, literalValue("actual"), gridField, literalValue("row-a"));

        MvcResult staleHead = putEntityForms(
                owner,
                projectId,
                Map.of(
                        "entity",
                        entity,
                        "expectedHead",
                        0,
                        "pristine",
                        List.of(pristine),
                        "edited",
                        List.of(formPayload(
                                formId,
                                descriptor,
                                textField,
                                literalValue("new"),
                                gridField,
                                literalValue("row-a")))));
        assertThat(staleHead.getResponse().getStatus()).isEqualTo(409);
        assertThat(read(staleHead).path("code").asString()).isEqualTo("STALE_HEAD");
        assertThat(commentLexical(projectId, entity)).isEqualTo("actual");

        MvcResult stalePristine = putEntityForms(
                owner,
                projectId,
                Map.of(
                        "entity",
                        entity,
                        "expectedHead",
                        head,
                        "pristine",
                        List.of(formPayload(
                                formId,
                                descriptor,
                                textField,
                                literalValue("stale-client"),
                                gridField,
                                literalValue("row-a"))),
                        "edited",
                        List.of(formPayload(
                                formId,
                                descriptor,
                                textField,
                                literalValue("new"),
                                gridField,
                                literalValue("row-a")))));
        assertThat(stalePristine.getResponse().getStatus()).isEqualTo(409);
        assertThat(read(stalePristine).path("code").asString()).isEqualTo("FORM_DATA_CHANGED");
        assertThat(commentLexical(projectId, entity)).isEqualTo("actual");

        MvcResult gridEdit = putEntityForms(
                owner,
                projectId,
                Map.of(
                        "entity",
                        entity,
                        "expectedHead",
                        head,
                        "pristine",
                        List.of(pristine),
                        "edited",
                        List.of(formPayload(
                                formId,
                                descriptor,
                                textField,
                                literalValue("actual"),
                                gridField,
                                literalValue("row-b")))));
        assertThat(gridEdit.getResponse().getStatus()).isEqualTo(400);
        assertThat(read(gridEdit).path("code").asString()).isEqualTo("VALIDATION_FAILED");
        assertThat(commentLexical(projectId, entity)).isEqualTo("actual");
    }

    @Test
    void round_trip_without_edits_keeps_head_and_viewers_cannot_save() throws Exception {
        SignedIn owner = owner();
        SignedIn viewer = account("viewer");
        ProjectId projectId = projectId(create(owner, "FormNoop"));
        roles.assign(projectId, new UserId(viewer.userId()), ProjectRole.CAN_VIEW);

        String entity = createClass(owner, projectId, "Glycine", List.of(THING));
        plantComment(projectId, entity, "same");

        UUID formId = UUID.randomUUID();
        UUID fieldId = UUID.randomUUID();
        Map<String, Object> descriptor = textDescriptor(formId, fieldId);
        putForm(owner, projectId, formId, descriptor, entityTypeCriteria("CLASS"));

        MvcResult loaded = getEntityForms(owner, projectId, entity);
        JsonNode formsBody = read(loaded);
        long head = formsBody.path("head").asLong();
        JsonNode pristineForm = form(formsBody, formId.toString());
        Map<String, Object> payload = Map.of(
                "entity",
                entity,
                "expectedHead",
                head,
                "pristine",
                List.of(jsonToMap(pristineForm)),
                "edited",
                List.of(jsonToMap(pristineForm)));

        MvcResult noop = putEntityForms(owner, projectId, payload);
        assertThat(noop.getResponse().getStatus())
                .as(noop.getResponse().getContentAsString())
                .isEqualTo(200);
        assertThat(read(noop).path("head").asLong()).isEqualTo(head);
        assertThat(commentLexical(projectId, entity)).isEqualTo("same");

        MvcResult forbidden = putEntityForms(viewer, projectId, payload);
        assertThat(forbidden.getResponse().getStatus()).isEqualTo(403);
        assertThat(read(forbidden).path("code").asString()).isEqualTo("PERMISSION_DENIED");
    }

    private Map<String, Object> textDescriptor(UUID formId, UUID fieldId) {
        Map<String, Object> control = new LinkedHashMap<>();
        control.put("type", "TEXT");
        control.put("placeholder", Map.of("en", "Enter comment"));
        control.put("stringType", "SIMPLE_STRING");
        control.put("lineMode", "SINGLE_LINE");

        Map<String, Object> field = new LinkedHashMap<>();
        field.put("id", fieldId.toString());
        field.put("owlBinding", Map.of("type", "PROPERTY", "property", COMMENT));
        field.put("label", Map.of("en", "Comment"));
        field.put("fieldRun", "START");
        field.put("control", control);
        field.put("repeatability", "NON_REPEATABLE");
        field.put("optionality", "OPTIONAL");
        field.put("readOnly", false);
        field.put("initialExpansionState", "COLLAPSED");
        field.put("help", Map.of("en", "Help text"));

        Map<String, Object> descriptor = new LinkedHashMap<>();
        descriptor.put("formId", formId.toString());
        descriptor.put("label", Map.of("en", "Amino acid"));
        descriptor.put("fields", List.of(field));
        return descriptor;
    }

    private Map<String, Object> mixedDescriptor(UUID formId, UUID textField, UUID gridField) {
        Map<String, Object> text = new LinkedHashMap<>();
        text.put("id", textField.toString());
        text.put("owlBinding", Map.of("type", "PROPERTY", "property", COMMENT));
        text.put("label", Map.of("en", "Comment"));
        text.put("fieldRun", "START");
        text.put(
                "control",
                Map.of(
                        "type",
                        "TEXT",
                        "placeholder",
                        Map.of("en", "c"),
                        "stringType",
                        "SIMPLE_STRING",
                        "lineMode",
                        "SINGLE_LINE"));
        text.put("repeatability", "NON_REPEATABLE");
        text.put("optionality", "OPTIONAL");
        text.put("readOnly", false);
        text.put("initialExpansionState", "COLLAPSED");
        text.put("help", Map.of("en", "Help"));

        Map<String, Object> grid = new LinkedHashMap<>();
        grid.put("id", gridField.toString());
        grid.put("owlBinding", Map.of("type", "PROPERTY", "property", COMMENT));
        grid.put("label", Map.of("en", "Grid"));
        grid.put("fieldRun", "START");
        grid.put("control", Map.of("type", "GRID"));
        grid.put("repeatability", "NON_REPEATABLE");
        grid.put("optionality", "OPTIONAL");
        grid.put("readOnly", false);
        grid.put("initialExpansionState", "COLLAPSED");
        grid.put("help", Map.of("en", "Grid help"));

        Map<String, Object> descriptor = new LinkedHashMap<>();
        descriptor.put("formId", formId.toString());
        descriptor.put("label", Map.of("en", "Mixed"));
        descriptor.put("fields", List.of(text, grid));
        return descriptor;
    }

    private Map<String, Object> formPayload(
            UUID formId, Map<String, Object> descriptor, UUID fieldId, Map<String, Object> value) {
        return formPayload(formId, descriptor, fieldId, value, null, null);
    }

    private Map<String, Object> formPayload(
            UUID formId,
            Map<String, Object> descriptor,
            UUID fieldId,
            Map<String, Object> value,
            UUID gridField,
            Map<String, Object> gridValue) {
        List<Map<String, Object>> values = new ArrayList<>();
        values.add(Map.of("fieldId", fieldId.toString(), "value", value));
        if (gridField != null) {
            values.add(Map.of("fieldId", gridField.toString(), "value", gridValue));
        }
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("formId", formId.toString());
        form.put("descriptor", descriptor);
        form.put("values", values);
        return form;
    }

    private static Map<String, Object> literalValue(String lexical) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("type", "literal");
        value.put("lexical", lexical);
        value.put("datatype", XSD_STRING);
        return value;
    }

    private JsonNode entityTypeCriteria(String type) throws Exception {
        return json.readTree("""
                {
                  "type": "CompositeCriteria",
                  "matchType": "ALL",
                  "criteria": [{
                    "type": "EntityTypeIsOneOf",
                    "types": ["%s"]
                  }]
                }
                """.formatted(type));
    }

    private void putForm(
            SignedIn user, ProjectId projectId, UUID formId, Map<String, Object> descriptor, JsonNode criteria)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("descriptor", descriptor);
        if (criteria != null) {
            body.put("criteria", criteria);
        }
        MvcResult result = putJson(user, "/api/projects/" + projectId + "/forms/" + formId, body);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
    }

    private String createClass(SignedIn owner, ProjectId projectId, String name, List<String> parents)
            throws Exception {
        MvcResult created = postJson(
                owner,
                "/api/projects/" + projectId + "/entities",
                Map.of("entityType", "CLASS", "names", List.of(name), "parents", parents));
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        return read(created).path("entities").get(0).path("iri").asString();
    }

    private void plantComment(ProjectId projectId, String entityIri, String comment) {
        OWLDataFactory data = OWLManager.getOWLDataFactory();
        OWLAxiom axiom = data.getOWLAnnotationAssertionAxiom(
                data.getRDFSComment(), IRI.create(entityIri), data.getOWLLiteral(comment));
        var handle = registry.get(projectId);
        OntologyKey key = handle.runtime().ontologies().keys().iterator().next();
        List<OntologyChange> changes = new ArrayList<>();
        changes.add(new AddAxiom(key, axiom));
        handle.pipeline().apply(new UserId("owner"), context -> new GeneratedChanges<>(changes, "comment"));
    }

    private String commentLexical(ProjectId projectId, String entityIri) {
        List<String> values = new ArrayList<>();
        for (OWLAnnotationAssertionAxiom axiom : commentAxioms(projectId, entityIri)) {
            values.add(((org.semanticweb.owlapi.model.OWLLiteral) axiom.getValue()).getLiteral());
        }
        assertThat(values).hasSize(1);
        return values.getFirst();
    }

    private List<OWLAnnotationAssertionAxiom> commentAxioms(ProjectId projectId, String entityIri) {
        OWLDataFactory data = OWLManager.getOWLDataFactory();
        return registry.get(projectId)
                .runtime()
                .ontologies()
                .annotationAssertions(IRI.create(entityIri))
                .filter(axiom -> axiom.getProperty().equals(data.getRDFSComment()))
                .filter(axiom -> axiom.getValue() instanceof org.semanticweb.owlapi.model.OWLLiteral)
                .toList();
    }

    private JsonNode classFrame(SignedIn user, ProjectId projectId, String iri) throws Exception {
        MvcResult result = send(
                user,
                get("/api/projects/{id}/frames/class", projectId.toString()).param("iri", iri));
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return read(result);
    }

    private void setCommentAnnotation(ObjectNode frame, String lexical) {
        ArrayNode annotations = (ArrayNode) frame.get("annotations");
        for (JsonNode annotation : annotations) {
            if (COMMENT.equals(annotation.path("property").path("iri").asString())) {
                ((ObjectNode) annotation.get("value")).put("lexical", lexical);
                return;
            }
        }
        ObjectNode annotation = annotations.addObject();
        ObjectNode property = annotation.putObject("property");
        property.put("iri", COMMENT);
        property.put("entityType", "ANNOTATION_PROPERTY");
        property.put("displayName", "rdfs:comment");
        property.put("hasChildren", false);
        property.put("deprecated", false);
        ObjectNode value = annotation.putObject("value");
        value.put("type", "literal");
        value.put("lexical", lexical);
        value.put("datatype", XSD_STRING);
    }

    private MvcResult getEntityForms(SignedIn user, ProjectId projectId, String entity) throws Exception {
        return send(
                user,
                get("/api/projects/{id}/entity-forms", projectId.toString()).param("entity", entity));
    }

    private MvcResult putEntityForms(SignedIn user, ProjectId projectId, Object body) throws Exception {
        return putJson(user, "/api/projects/" + projectId + "/entity-forms", body);
    }

    private static JsonNode form(JsonNode body, String formId) {
        for (JsonNode form : body.path("forms")) {
            if (formId.equals(form.path("formId").asString())) {
                return form;
            }
        }
        throw new AssertionError("missing form " + formId);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> jsonToMap(JsonNode node) throws Exception {
        return json.convertValue(node, Map.class);
    }

    private SignedIn owner() throws Exception {
        return account("owner", "PROJECT_CREATOR");
    }

    private SignedIn account(String role, String... appRoles) throws Exception {
        String userId = "p673-" + role + "-" + suffix;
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
        Cookie updated = login.getResponse().getCookie(CSRF_COOKIE);
        return new SignedIn(userId, session, updated == null ? csrf : updated);
    }

    private MvcResult create(SignedIn user, String name) throws Exception {
        return postJson(user, "/api/projects", new CreateProject(name, "Entity form save", null));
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

    private ProjectId projectId(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(201);
        return ProjectId.of(read(result).path("projectId").asString());
    }

    private JsonNode read(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private record SignedIn(String userId, MockHttpSession session, Cookie csrf) {}

    private record Login(String username, String password) {}

    private record CreateProject(String name, String description, String ontologyIri) {}
}
