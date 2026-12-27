package wprebuild.app.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
import wprebuild.kernel.id.UserId;

/**
 * Losing ownership closes SSE and long-polls and drops the ring so a reconnect resyncs (P10-02).
 *
 * <p>GateGuard facts: Surefire {@code OwnershipLostListenerTest} via tasks/P10/P10-02 lines 41 and
 * 62; Glob found none; no production data files; user asked {@code 完成 P10-02}.
 */
@DatabaseTest
@AutoConfigureMockMvc
class OwnershipLostListenerTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String THING = "http://www.w3.org/2002/07/owl#Thing";

    private final MockMvc mockMvc;
    private final JsonMapper json;
    private final UserService users;
    private final ProjectEventHub hub;
    private final ApplicationEventPublisher events;

    OwnershipLostListenerTest(
            MockMvc mockMvc,
            JsonMapper json,
            UserService users,
            ProjectEventHub hub,
            ApplicationEventPublisher events) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.hub = hub;
        this.events = events;
    }

    @Test
    void ownership_lost_completes_subscribers_and_resyncs_the_forgotten_buffer() throws Exception {
        SignedIn owner = owner();
        UserId user = new UserId(owner.userId());
        ProjectId lost = createProject(owner, "Lost");
        ProjectId kept = createProject(owner, "Kept");
        createClass(owner, lost, "Pallet");
        createClass(owner, kept, "Bin");

        CountDownLatch sseDone = new CountDownLatch(1);
        ProjectEventHub.Subscription live =
                hub.subscribe(lost, user, OptionalLong.empty(), new ProjectEventHub.LiveSink() {
                    @Override
                    public void onEvents(ProjectEventHub.Delivery delivery) {}

                    @Override
                    public void onHeartbeat() {}

                    @Override
                    public void onShutdown() {
                        sseDone.countDown();
                    }
                });
        AtomicReference<ProjectEventHub.Delivery> polled = new AtomicReference<>();
        CountDownLatch pollDone = new CountDownLatch(1);
        ProjectEventHub.PollTicket ticket = hub.park(lost, user, 2, delivery -> {
            polled.set(delivery);
            pollDone.countDown();
        });
        assertThat(ticket).isNotNull();

        events.publishEvent(new ProjectOwnershipLost(lost, ProjectOwnershipLost.Reason.DRAIN));

        assertThat(sseDone.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(pollDone.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(polled.get()).isEqualTo(ProjectEventHub.Delivery.empty());
        live.close();

        ProjectEventHub.Delivery replay = hub.catchup(lost, 1);
        assertThat(replay.resync()).isTrue();

        ProjectEventHub.Delivery other = hub.catchup(kept, 1);
        assertThat(other.resync()).isFalse();
        assertThat(other.events()).isNotEmpty();
    }

    private SignedIn owner() throws Exception {
        String userId = "p1002-events-" + java.util.UUID.randomUUID().toString().substring(0, 8);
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
        return new SignedIn(userId, session, updated == null ? csrf : updated);
    }

    private ProjectId createProject(SignedIn owner, String name) throws Exception {
        MvcResult created = postJson(owner, "/api/projects", new CreateProject(name, "Stock"));
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        return ProjectId.of(read(created).path("projectId").asString());
    }

    private void createClass(SignedIn owner, ProjectId projectId, String name) throws Exception {
        MvcResult created = postJson(
                owner,
                "/api/projects/" + projectId + "/entities",
                new CreateEntitiesBody("CLASS", List.of(name), List.of(THING)));
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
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

    private record SignedIn(String userId, MockHttpSession session, Cookie csrf) {}

    private record Login(String username, String password) {}

    private record CreateProject(String name, String description) {}

    private record CreateEntitiesBody(String entityType, List<String> names, List<String> parents) {}
}
