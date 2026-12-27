package wprebuild.app.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.UserService;
import wprebuild.app.cluster.ProjectOwnershipLost;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;

/**
 * Losing ownership closes the Lucene handle; a later search rebuilds or catches up (P10-02).
 *
 * <p>GateGuard facts: Surefire {@code OwnershipLostIndexCloserTest} via tasks/P10/P10-02 lines 42
 * and 62; Glob found none; Lucene under temp {@code wp.data-dir/search/<projectId>}; user asked
 * {@code 完成 P10-02}.
 */
@DatabaseTest
@AutoConfigureMockMvc
class OwnershipLostIndexCloserTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String THING = "http://www.w3.org/2002/07/owl#Thing";

    private final MockMvc mockMvc;
    private final JsonMapper json;
    private final UserService users;
    private final ProjectSearchIndex index;
    private final DataDirectoryProperties dataDirectory;
    private final ApplicationEventPublisher events;

    OwnershipLostIndexCloserTest(
            MockMvc mockMvc,
            JsonMapper json,
            UserService users,
            ProjectSearchIndex index,
            DataDirectoryProperties dataDirectory,
            ApplicationEventPublisher events) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.index = index;
        this.dataDirectory = dataDirectory;
        this.events = events;
    }

    @Test
    void search_after_ownership_lost_rebuilds_or_updates_and_stays_correct() throws Exception {
        SignedIn owner = owner();
        ProjectId projectId = createProject(owner);
        long firstRevision = createClass(owner, projectId, "Carton");
        assertThat(names(search(owner, projectId, "car"))).contains("Carton");
        assertThat(index.indexedRevision(projectId)).isEqualTo(firstRevision);
        assertThat(dataDirectory.indexDirectory(projectId)).isDirectory();

        events.publishEvent(new ProjectOwnershipLost(projectId, ProjectOwnershipLost.Reason.DRAIN));

        long secondRevision = createClass(owner, projectId, "Pallet");
        JsonNode hits = search(owner, projectId, "pal");
        assertThat(names(hits)).contains("Pallet");
        assertThat(names(search(owner, projectId, "car"))).contains("Carton");
        assertThat(index.indexedRevision(projectId)).isEqualTo(secondRevision);
        assertThat(dataDirectory.indexDirectory(projectId)).isDirectory();
    }

    private long createClass(SignedIn owner, ProjectId projectId, String name) throws Exception {
        MvcResult created = postJson(
                owner,
                "/api/projects/" + projectId + "/entities",
                new CreateEntitiesBody("CLASS", List.of(name), List.of(THING)));
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        return read(created).path("revision").asLong();
    }

    private JsonNode search(SignedIn user, ProjectId projectId, String query) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/projects/{id}/search", projectId.toString())
                        .param("q", query)
                        .param("limit", "20")
                        .session(user.session()))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return read(result);
    }

    private SignedIn owner() throws Exception {
        String userId = "p1002-search-" + java.util.UUID.randomUUID().toString().substring(0, 8);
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
        Cookie updated = login.getResponse().getCookie(CSRF_COOKIE);
        return new SignedIn(session, updated == null ? csrf : updated);
    }

    private ProjectId createProject(SignedIn owner) throws Exception {
        MvcResult created = postJson(owner, "/api/projects", new CreateProject("Warehouse", "Stock"));
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        return ProjectId.of(read(created).path("projectId").asString());
    }

    private MvcResult postJson(SignedIn user, String path, Object body) throws Exception {
        return mockMvc.perform(post(path)
                        .session(user.session())
                        .cookie(user.csrf())
                        .header(CSRF_HEADER, user.csrf().getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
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

    private static List<String> names(JsonNode nodes) {
        List<String> values = new ArrayList<>();
        nodes.forEach(node -> values.add(node.path("displayName").asString()));
        return values;
    }

    private record SignedIn(MockHttpSession session, Cookie csrf) {}

    private record Login(String username, String password) {}

    private record CreateProject(String name, String description) {}

    private record CreateEntitiesBody(String entityType, List<String> names, List<String> parents) {}
}
