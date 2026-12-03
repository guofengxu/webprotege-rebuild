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
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.stereotype.Component;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.JdbcRoleAssignmentRepository;
import wprebuild.app.access.ProjectRole;
import wprebuild.app.access.UserService;
import wprebuild.app.support.DatabaseTest;
import wprebuild.app.tag.EntityTagsChangedEvent;
import wprebuild.app.tag.ProjectTag;
import wprebuild.app.tag.ProjectTagsChangedEvent;
import wprebuild.app.tag.TagDomainEventsCommitted;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Project and entity tag REST API (P6-94 / BS-23): get/set the catalogue, get/update explicit entity
 * tags, and publish Spring domain events after a successful write.
 *
 * <p>GateGuard facts: called by Surefire as {@code TagApiTest} from {@code tasks/P6/P6-94-tag-api.md}
 * line 47; Glob found none; no data files; user asked {@code 完成下一个任务卡}.
 */
@DatabaseTest
@AutoConfigureMockMvc
@Import(TagApiTest.EventCapture.class)
class TagApiTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String ENTITY = "http://example.org/AminoAcid";

    private static final String ENTITY_TYPE = "CLASS";

    private static final List<Object> SAMPLE_CRITERIA = List.of(Map.of("type", "EntityTypeIs", "entityType", "CLASS"));

    private final MockMvc mockMvc;
    private final JsonMapper json;
    private final UserService users;
    private final JdbcRoleAssignmentRepository roles;
    private final EventCapture capture;
    private final String suffix = UUID.randomUUID().toString().substring(0, 8);

    TagApiTest(
            MockMvc mockMvc,
            JsonMapper json,
            UserService users,
            JdbcRoleAssignmentRepository roles,
            EventCapture capture) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.roles = roles;
        this.capture = capture;
    }

    @BeforeEach
    void clearEvents() {
        capture.clear();
    }

    @Test
    void missing_write_actions_are_forbidden() throws Exception {
        SignedIn owner = owner();
        SignedIn viewer = account("viewer");
        SignedIn commenter = account("commenter");
        ProjectId projectId = projectId(create(owner, "Tags"));
        roles.assign(projectId, new UserId(viewer.userId()), ProjectRole.CAN_VIEW);
        roles.assign(projectId, new UserId(commenter.userId()), ProjectRole.CAN_COMMENT);

        List<Map<String, Object>> catalogue = List.of(tag("Keep", null));
        assertThat(putJson(viewer, tagsPath(projectId), catalogue).getResponse().getStatus())
                .isEqualTo(403);
        assertThat(putJson(commenter, tagsPath(projectId), catalogue)
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
        assertThat(putJson(viewer, entityPath(projectId), updateBody(List.of(), List.of()))
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);

        MvcResult listed = getJson(viewer, tagsPath(projectId));
        assertThat(listed.getResponse().getStatus()).isEqualTo(200);
        assertThat(read(listed).isArray()).isTrue();
    }

    @Test
    void replace_catalogue_strips_dropped_tags_and_emits_domain_events() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = projectId(create(owner, "Tags"));

        MvcResult created = putJson(owner, tagsPath(projectId), List.of(tag("Keep", null), tag("Drop", null)));
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode catalogue = read(created);
        String keepId = idOf(catalogue, "Keep");
        String dropId = idOf(catalogue, "Drop");

        MvcResult tagged = putJson(owner, entityPath(projectId), updateBody(List.of(), List.of(keepId, dropId)));
        assertThat(tagged.getResponse().getStatus())
                .as(tagged.getResponse().getContentAsString())
                .isEqualTo(200);
        capture.clear();

        Map<String, Object> keep = tag("Keep", null);
        keep.put("tagId", keepId);
        MvcResult replaced = putJson(owner, tagsPath(projectId), List.of(keep));
        assertThat(replaced.getResponse().getStatus())
                .as(replaced.getResponse().getContentAsString())
                .isEqualTo(200);
        assertThat(read(replaced)).hasSize(1);
        assertThat(read(replaced).get(0).path("label").asString()).isEqualTo("Keep");

        MvcResult remaining = getEntity(owner, projectId);
        assertThat(remaining.getResponse().getStatus()).isEqualTo(200);
        JsonNode tags = read(remaining).path("tags");
        assertThat(tags).hasSize(1);
        assertThat(tags.get(0).path("tagId").asString()).isEqualTo(keepId);

        assertThat(capture.ofType(ProjectTagsChangedEvent.class)).hasSize(1);
        List<EntityTagsChangedEvent> entityEvents = capture.ofType(EntityTagsChangedEvent.class);
        assertThat(entityEvents).hasSize(1);
        assertThat(entityEvents.get(0).projectId()).isEqualTo(projectId);
        assertThat(entityEvents.get(0).entityIri()).isEqualTo(ENTITY);
        assertThat(entityEvents.get(0).entityType()).isEqualTo(ENTITY_TYPE);
        assertThat(entityEvents.get(0).tags()).extracting(ProjectTag::tagId).containsExactly(UUID.fromString(keepId));
    }

    @Test
    void entity_diff_leaves_tags_absent_from_from() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = projectId(create(owner, "Tags"));
        JsonNode catalogue =
                read(putJson(owner, tagsPath(projectId), List.of(tag("A", null), tag("B", null), tag("C", null))));
        String a = idOf(catalogue, "A");
        String b = idOf(catalogue, "B");
        String c = idOf(catalogue, "C");

        assertThat(putJson(owner, entityPath(projectId), updateBody(List.of(), List.of(a, b, c)))
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);

        MvcResult diff = putJson(owner, entityPath(projectId), updateBody(List.of(a, b), List.of(b)));
        assertThat(diff.getResponse().getStatus())
                .as(diff.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode tags = read(diff).path("tags");
        assertThat(labels(tags)).containsExactlyInAnyOrder("B", "C");

        JsonNode afterGet = read(getEntity(owner, projectId)).path("tags");
        assertThat(labels(afterGet)).containsExactlyInAnyOrder("B", "C");
    }

    @Test
    void read_returns_only_explicit_tags_and_echoes_criteria_without_matching() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = projectId(create(owner, "Tags"));

        Map<String, Object> auto = tag("Auto", SAMPLE_CRITERIA);
        auto.put("description", "by type");
        auto.put("color", "#111111");
        auto.put("backgroundColor", "#eeeeee");
        MvcResult saved = putJson(owner, tagsPath(projectId), List.of(auto));
        assertThat(saved.getResponse().getStatus())
                .as(saved.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode stored = read(saved).get(0);
        assertThat(stored.path("label").asString()).isEqualTo("Auto");
        assertThat(stored.path("description").asString()).isEqualTo("by type");
        assertThat(stored.path("color").asString()).isEqualTo("#111111");
        assertThat(stored.path("backgroundColor").asString()).isEqualTo("#eeeeee");
        assertThat(stored.path("criteria")).isEqualTo(json.valueToTree(SAMPLE_CRITERIA));

        JsonNode listed = read(getJson(owner, tagsPath(projectId)));
        assertThat(listed.get(0).path("criteria")).isEqualTo(json.valueToTree(SAMPLE_CRITERIA));

        MvcResult entity = getEntity(owner, projectId);
        assertThat(entity.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = read(entity);
        assertThat(body.path("entity").asString()).isEqualTo(ENTITY);
        assertThat(body.path("entityType").asString()).isEqualTo(ENTITY_TYPE);
        assertThat(body.path("tags")).isEmpty();
    }

    @Test
    void blank_or_duplicate_label_is_rejected() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = projectId(create(owner, "Tags"));

        MvcResult blank = putJson(owner, tagsPath(projectId), List.of(tag("  ", null)));
        assertThat(blank.getResponse().getStatus()).isEqualTo(400);

        MvcResult duplicate = putJson(owner, tagsPath(projectId), List.of(tag("Same", null), tag("Same", null)));
        assertThat(duplicate.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void commenter_can_update_entity_tags() throws Exception {
        SignedIn owner = owner();
        SignedIn commenter = account("commenter");
        ProjectId projectId = projectId(create(owner, "Tags"));
        roles.assign(projectId, new UserId(commenter.userId()), ProjectRole.CAN_COMMENT);
        JsonNode catalogue = read(putJson(owner, tagsPath(projectId), List.of(tag("Keep", null))));
        String keepId = idOf(catalogue, "Keep");

        MvcResult updated = putJson(commenter, entityPath(projectId), updateBody(List.of(), List.of(keepId)));
        assertThat(updated.getResponse().getStatus())
                .as(updated.getResponse().getContentAsString())
                .isEqualTo(200);
        assertThat(labels(read(updated).path("tags"))).containsExactly("Keep");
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
        body.put("criteria", criteria == null ? List.of() : criteria);
        return body;
    }

    private Map<String, Object> updateBody(List<String> from, List<String> to) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("entity", ENTITY);
        body.put("entityType", ENTITY_TYPE);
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

    private MvcResult getEntity(SignedIn user, ProjectId projectId) throws Exception {
        return send(user, get(entityPath(projectId)).param("entity", ENTITY).param("entityType", ENTITY_TYPE));
    }

    private SignedIn owner() throws Exception {
        return account("owner", "PROJECT_CREATOR");
    }

    private SignedIn account(String role, String... appRoles) throws Exception {
        String userId = "p694-" + role + "-" + suffix;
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
        return postJson(user, "/api/projects", new CreateProject(name, "Tags", null));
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

    @Component
    static class EventCapture {
        private final List<Object> events = new CopyOnWriteArrayList<>();

        @EventListener
        void onCatalogueBatch(TagDomainEventsCommitted event) {
            // Unpack so ofType(ProjectTagsChangedEvent / EntityTagsChangedEvent) still works.
            events.addAll(event.events());
        }

        @EventListener
        void onEntityTags(EntityTagsChangedEvent event) {
            events.add(event);
        }

        void clear() {
            events.clear();
        }

        <T> List<T> ofType(Class<T> type) {
            List<T> matched = new ArrayList<>();
            for (Object event : events) {
                if (type.isInstance(event)) {
                    matched.add(type.cast(event));
                }
            }
            return matched;
        }
    }

    private record SignedIn(String userId, MockHttpSession session, Cookie csrf) {}

    private record Login(String username, String password) {}

    private record CreateProject(String name, String description, String ontologyIri) {}
}
