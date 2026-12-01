package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import jakarta.servlet.http.Cookie;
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
import wprebuild.app.access.JdbcRoleAssignmentRepository;
import wprebuild.app.access.ProjectRole;
import wprebuild.app.access.UserService;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Entity watch REST API (P6-86 / BS-21): get/set the current user's watch on one named entity and
 * list that user's watches with display names.
 *
 * <p>GateGuard facts: called by Surefire as {@code WatchApiTest} from {@code tasks/P6/P6-86-watch-api.md}
 * line 46; Glob found none; no data files; user asked {@code 完成下一个任务卡}.
 */
@DatabaseTest
@AutoConfigureMockMvc
class WatchApiTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String GONE_IRI = "http://example.org/Gone#Missing";

    private final MockMvc mockMvc;
    private final JsonMapper json;
    private final UserService users;
    private final JdbcRoleAssignmentRepository roles;
    private final String suffix = UUID.randomUUID().toString().substring(0, 8);

    WatchApiTest(MockMvc mockMvc, JsonMapper json, UserService users, JdbcRoleAssignmentRepository roles) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.roles = roles;
    }

    @Test
    void outsider_is_forbidden() throws Exception {
        SignedIn owner = owner();
        SignedIn stranger = account("stranger");
        ProjectId projectId = projectId(create(owner, "Watches"));

        assertThat(getJson(stranger, listPath(projectId)).getResponse().getStatus())
                .isEqualTo(403);
        assertThat(getEntity(stranger, projectId, "http://example.org/A", "CLASS")
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
        assertThat(putJson(
                                stranger,
                                entityPath(projectId),
                                Map.of("entity", "http://example.org/A", "entityType", "CLASS", "watchType", "ENTITY"))
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
    }

    @Test
    void set_branch_then_read_then_clear() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = projectId(create(owner, "Watches"));
        String entity = createClass(owner, projectId, "AminoAcid");

        MvcResult set = putJson(
                owner, entityPath(projectId), Map.of("entity", entity, "entityType", "CLASS", "watchType", "BRANCH"));
        assertThat(set.getResponse().getStatus())
                .as(set.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode setBody = read(set);
        assertThat(setBody.path("watchType").asString()).isEqualTo("BRANCH");
        assertThat(setBody.path("entity").asString()).isEqualTo(entity);
        assertThat(setBody.path("entityType").asString()).isEqualTo("CLASS");
        assertThat(setBody.path("displayName").asString()).isEqualTo("AminoAcid");

        MvcResult got = getEntity(owner, projectId, entity, "CLASS");
        assertThat(got.getResponse().getStatus()).isEqualTo(200);
        assertThat(read(got).path("watchType").asString()).isEqualTo("BRANCH");

        Map<String, Object> clear = new LinkedHashMap<>();
        clear.put("entity", entity);
        clear.put("entityType", "CLASS");
        clear.put("watchType", null);
        MvcResult cleared = putJson(owner, entityPath(projectId), clear);
        assertThat(cleared.getResponse().getStatus())
                .as(cleared.getResponse().getContentAsString())
                .isEqualTo(200);
        assertThat(read(cleared).path("watchType").isNull()).isTrue();

        MvcResult after = getEntity(owner, projectId, entity, "CLASS");
        assertThat(after.getResponse().getStatus()).isEqualTo(200);
        assertThat(read(after).path("watchType").isNull()).isTrue();
        assertThat(read(listJson(owner, projectId)).isArray()).isTrue();
        assertThat(read(listJson(owner, projectId))).isEmpty();
    }

    @Test
    void cannot_change_another_users_watches() throws Exception {
        SignedIn owner = owner();
        SignedIn viewer = account("viewer");
        ProjectId projectId = projectId(create(owner, "Watches"));
        roles.assign(projectId, new UserId(viewer.userId()), ProjectRole.CAN_VIEW);
        String entity = createClass(owner, projectId, "Residue");

        assertThat(putJson(
                                owner,
                                entityPath(projectId),
                                Map.of("entity", entity, "entityType", "CLASS", "watchType", "BRANCH"))
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);

        Map<String, Object> forged = new LinkedHashMap<>();
        forged.put("entity", entity);
        forged.put("entityType", "CLASS");
        forged.put("watchType", "ENTITY");
        forged.put("userId", owner.userId());
        MvcResult viewerSet = putJson(viewer, entityPath(projectId), forged);
        assertThat(viewerSet.getResponse().getStatus())
                .as(viewerSet.getResponse().getContentAsString())
                .isEqualTo(200);
        assertThat(read(viewerSet).path("watchType").asString()).isEqualTo("ENTITY");

        assertThat(read(getEntity(owner, projectId, entity, "CLASS"))
                        .path("watchType")
                        .asString())
                .isEqualTo("BRANCH");
        assertThat(read(getEntity(viewer, projectId, entity, "CLASS"))
                        .path("watchType")
                        .asString())
                .isEqualTo("ENTITY");

        JsonNode ownerList = read(listJson(owner, projectId));
        assertThat(ownerList).hasSize(1);
        assertThat(ownerList.get(0).path("watchType").asString()).isEqualTo("BRANCH");
        JsonNode viewerList = read(listJson(viewer, projectId));
        assertThat(viewerList).hasSize(1);
        assertThat(viewerList.get(0).path("watchType").asString()).isEqualTo("ENTITY");
    }

    @Test
    void anonymous_individual_is_rejected() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = projectId(create(owner, "Watches"));

        MvcResult blankNode = putJson(
                owner,
                entityPath(projectId),
                Map.of("entity", "_:b1", "entityType", "NAMED_INDIVIDUAL", "watchType", "ENTITY"));
        assertThat(blankNode.getResponse().getStatus()).isEqualTo(400);

        MvcResult anonymousType = putJson(
                owner,
                entityPath(projectId),
                Map.of(
                        "entity",
                        "http://example.org/Anon",
                        "entityType",
                        "ANONYMOUS_INDIVIDUAL",
                        "watchType",
                        "ENTITY"));
        assertThat(anonymousType.getResponse().getStatus()).isEqualTo(400);

        MvcResult getBlank = getEntity(owner, projectId, "_:b1", "NAMED_INDIVIDUAL");
        assertThat(getBlank.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void list_includes_display_name_and_entity_type() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = projectId(create(owner, "Watches"));
        String present = createClass(owner, projectId, "AminoAcid");

        assertThat(putJson(
                                owner,
                                entityPath(projectId),
                                Map.of("entity", present, "entityType", "CLASS", "watchType", "ENTITY"))
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(putJson(
                                owner,
                                entityPath(projectId),
                                Map.of("entity", GONE_IRI, "entityType", "CLASS", "watchType", "BRANCH"))
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);

        JsonNode listed = read(listJson(owner, projectId));
        assertThat(listed).hasSize(2);
        JsonNode amino = item(listed, present);
        assertThat(amino.path("entityType").asString()).isEqualTo("CLASS");
        assertThat(amino.path("watchType").asString()).isEqualTo("ENTITY");
        assertThat(amino.path("displayName").asString()).isEqualTo("AminoAcid");
        JsonNode gone = item(listed, GONE_IRI);
        assertThat(gone.path("entityType").asString()).isEqualTo("CLASS");
        assertThat(gone.path("watchType").asString()).isEqualTo("BRANCH");
        assertThat(gone.path("displayName").asString()).isEqualTo("Missing");
    }

    private static JsonNode item(JsonNode listed, String entity) {
        for (JsonNode node : listed) {
            if (entity.equals(node.path("entity").asString())) {
                return node;
            }
        }
        throw new AssertionError("missing watch for " + entity);
    }

    private String createClass(SignedIn owner, ProjectId projectId, String name) throws Exception {
        MvcResult created = postJson(
                owner,
                "/api/projects/" + projectId + "/entities",
                Map.of("entityType", "CLASS", "names", List.of(name), "parents", List.of()));
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        return read(created).path("entities").get(0).path("iri").asString();
    }

    private String listPath(ProjectId projectId) {
        return "/api/projects/" + projectId + "/watches";
    }

    private String entityPath(ProjectId projectId) {
        return "/api/projects/" + projectId + "/watches/entity";
    }

    private MvcResult getEntity(SignedIn user, ProjectId projectId, String entity, String entityType) throws Exception {
        return send(user, get(entityPath(projectId)).param("entity", entity).param("entityType", entityType));
    }

    private MvcResult listJson(SignedIn user, ProjectId projectId) throws Exception {
        return getJson(user, listPath(projectId));
    }

    private SignedIn owner() throws Exception {
        return account("owner", "PROJECT_CREATOR");
    }

    private SignedIn account(String role, String... appRoles) throws Exception {
        String userId = "p686-" + role + "-" + suffix;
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

    private MvcResult create(SignedIn user, String name) throws Exception {
        return postJson(user, "/api/projects", new CreateProject(name, "Watches", null));
    }

    private MvcResult getJson(SignedIn user, String path) throws Exception {
        return send(user, get(path));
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
