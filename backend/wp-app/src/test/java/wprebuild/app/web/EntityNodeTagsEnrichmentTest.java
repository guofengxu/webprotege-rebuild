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
 * Hierarchy and search EntityNode payloads carry explicit tag summaries (P6-95 / BS-23). Criteria
 * are stored, never evaluated into extra tags.
 *
 * <p>GateGuard facts: called by Surefire as {@code EntityNodeTagsEnrichmentTest} from
 * {@code tasks/P6/P6-95-entity-node-tags.md} line 44; Glob found TagApiTest and HierarchyQueryTest;
 * no data files; user asked {@code 完成下一个任务卡}.
 */
@DatabaseTest
@AutoConfigureMockMvc
class EntityNodeTagsEnrichmentTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String THING = "http://www.w3.org/2002/07/owl#Thing";

    private static final List<Object> SAMPLE_CRITERIA = List.of(Map.of("type", "EntityTypeIs", "entityType", "CLASS"));

    private final MockMvc mockMvc;
    private final JsonMapper json;
    private final UserService users;
    private final String suffix = UUID.randomUUID().toString().substring(0, 8);

    EntityNodeTagsEnrichmentTest(MockMvc mockMvc, JsonMapper json, UserService users) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
    }

    @Test
    void children_include_explicit_tags_and_empty_array_when_untagged() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = createProject(owner);
        String taggedIri = createClass(owner, projectId, "Pallet");
        String untaggedIri = createClass(owner, projectId, "Bin");
        String keepId = seedCatalogueAndTag(owner, projectId, taggedIri);

        JsonNode children = hierarchy(owner, projectId, "class/children", "parent", THING);
        JsonNode tagged = find(children, taggedIri);
        JsonNode untagged = find(children, untaggedIri);

        assertTagSummary(tagged.path("tags"), keepId, "Keep", "#ff0000", "#ffe0e0");
        assertThat(untagged.path("tags").isArray()).isTrue();
        assertThat(untagged.path("tags")).isEmpty();
        assertThat(labels(tagged.path("tags"))).doesNotContain("Auto");
        assertThat(labels(untagged.path("tags"))).doesNotContain("Auto");
    }

    @Test
    void paths_and_search_hits_include_explicit_tags() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = createProject(owner);
        String taggedIri = createClass(owner, projectId, "Pallet");
        String keepId = seedCatalogueAndTag(owner, projectId, taggedIri);

        JsonNode path = hierarchy(owner, projectId, "class/paths", "entity", taggedIri);
        assertThat(path).hasSize(1);
        JsonNode thing = find(path.get(0), THING);
        JsonNode pallet = find(path.get(0), taggedIri);
        assertThat(thing.path("tags").isArray()).isTrue();
        assertThat(thing.path("tags")).isEmpty();
        assertTagSummary(pallet.path("tags"), keepId, "Keep", "#ff0000", "#ffe0e0");

        JsonNode hits = search(owner, projectId, "pal");
        JsonNode hit = find(hits, taggedIri);
        assertTagSummary(hit.path("tags"), keepId, "Keep", "#ff0000", "#ffe0e0");
        assertThat(labels(hit.path("tags"))).doesNotContain("Auto");
    }

    @Test
    void class_frame_subject_keeps_empty_tags() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = createProject(owner);
        String taggedIri = createClass(owner, projectId, "Pallet");
        seedCatalogueAndTag(owner, projectId, taggedIri);

        MvcResult frame = send(
                owner,
                get("/api/projects/{id}/frames/class", projectId.toString()).param("iri", taggedIri));
        assertThat(frame.getResponse().getStatus())
                .as(frame.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode subject = read(frame).path("subject");
        assertThat(subject.path("iri").asString()).isEqualTo(taggedIri);
        assertThat(subject.path("tags").isArray()).isTrue();
        assertThat(subject.path("tags")).isEmpty();
    }

    private String seedCatalogueAndTag(SignedIn owner, ProjectId projectId, String entityIri) throws Exception {
        Map<String, Object> keep = tag("Keep", List.of());
        Map<String, Object> auto = tag("Auto", SAMPLE_CRITERIA);
        MvcResult saved = putJson(owner, tagsPath(projectId), List.of(keep, auto));
        assertThat(saved.getResponse().getStatus())
                .as(saved.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode catalogue = read(saved);
        String keepId = idOf(catalogue, "Keep");
        MvcResult tagged = putJson(owner, entityPath(projectId), updateBody(entityIri, List.of(), List.of(keepId)));
        assertThat(tagged.getResponse().getStatus())
                .as(tagged.getResponse().getContentAsString())
                .isEqualTo(200);
        return keepId;
    }

    private static void assertTagSummary(JsonNode tags, String tagId, String label, String color, String background) {
        assertThat(tags.isArray()).isTrue();
        assertThat(tags).hasSize(1);
        JsonNode tag = tags.get(0);
        assertThat(tag.path("tagId").asString()).isEqualTo(tagId);
        assertThat(tag.path("label").asString()).isEqualTo(label);
        assertThat(tag.path("color").asString()).isEqualTo(color);
        assertThat(tag.path("backgroundColor").asString()).isEqualTo(background);
        assertThat(tag.path("criteria").isMissingNode()).isTrue();
        assertThat(tag.path("description").isMissingNode()).isTrue();
    }

    private JsonNode hierarchy(SignedIn user, ProjectId projectId, String path, String param, String value)
            throws Exception {
        MvcResult result = send(
                user,
                get("/api/projects/{id}/hierarchies/" + path, projectId.toString())
                        .param(param, value));
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return read(result);
    }

    private JsonNode search(SignedIn user, ProjectId projectId, String query) throws Exception {
        MvcResult result = send(
                user,
                get("/api/projects/{id}/search", projectId.toString())
                        .param("q", query)
                        .param("limit", "20"));
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return read(result);
    }

    private String createClass(SignedIn owner, ProjectId projectId, String name) throws Exception {
        MvcResult created = postJson(
                owner,
                "/api/projects/" + projectId + "/entities",
                new CreateEntitiesBody("CLASS", List.of(name), null, List.of(THING)));
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        JsonNode entities = read(created).path("entities");
        assertThat(entities).hasSize(1);
        return entities.get(0).path("iri").asString();
    }

    private SignedIn owner() throws Exception {
        String userId = "p695-owner-" + suffix;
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
        return new SignedIn(session, csrfAfter == null ? csrf : csrfAfter);
    }

    private ProjectId createProject(SignedIn user) throws Exception {
        MvcResult created = postJson(user, "/api/projects", new CreateProject("Tags", "EntityNode tags", null));
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        return ProjectId.of(read(created).path("projectId").asString());
    }

    private static JsonNode find(JsonNode nodes, String iri) {
        for (JsonNode node : nodes) {
            if (iri.equals(node.path("iri").asString())) {
                return node;
            }
        }
        throw new AssertionError("missing " + iri + " in " + nodes);
    }

    private static List<String> labels(JsonNode tags) {
        List<String> values = new ArrayList<>();
        for (JsonNode tag : tags) {
            values.add(tag.path("label").asString());
        }
        return values;
    }

    private static String idOf(JsonNode catalogue, String label) {
        for (JsonNode tag : catalogue) {
            if (label.equals(tag.path("label").asString())) {
                return tag.path("tagId").asString();
            }
        }
        throw new AssertionError("missing tag " + label);
    }

    private static Map<String, Object> tag(String label, List<Object> criteria) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("label", label);
        body.put("description", "");
        body.put("color", "#ff0000");
        body.put("backgroundColor", "#ffe0e0");
        body.put("criteria", criteria);
        return body;
    }

    private Map<String, Object> updateBody(String entity, List<String> from, List<String> to) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("entity", entity);
        body.put("entityType", "CLASS");
        body.put("from", from);
        body.put("to", to);
        return body;
    }

    private String tagsPath(ProjectId projectId) {
        return "/api/projects/" + projectId + "/tags";
    }

    private String entityPath(ProjectId projectId) {
        return "/api/projects/" + projectId + "/tags/entity";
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

    private record SignedIn(MockHttpSession session, Cookie csrf) {}

    private record Login(String username, String password) {}

    private record CreateProject(String name, String description, String ontologyIri) {}

    private record CreateEntitiesBody(String entityType, List<String> names, String lang, List<String> parents) {}
}
