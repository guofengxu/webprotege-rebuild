package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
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
import wprebuild.app.discussion.CommentDeletedEvent;
import wprebuild.app.discussion.CommentPostedEvent;
import wprebuild.app.discussion.CommentUpdatedEvent;
import wprebuild.app.discussion.DiscussionStatus;
import wprebuild.app.discussion.DiscussionThreadCreatedEvent;
import wprebuild.app.discussion.DiscussionThreadRepository;
import wprebuild.app.discussion.DiscussionThreadStatusChangedEvent;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Entity discussion REST API (P6-76 / BS-19).
 *
 * <p>GateGuard facts: called by Surefire as {@code DiscussionApiTest}; Glob found none; uses
 * {@code entity_discussion_thread}/{@code entity_discussion_comment}; user asked {@code 完成下一个任务卡}.
 */
@DatabaseTest
@AutoConfigureMockMvc
@Import(DiscussionApiTest.EventCapture.class)
class DiscussionApiTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String ENTITY = "http://example.org/AminoAcid";

    private static final String ENTITY_TYPE = "CLASS";

    private final MockMvc mockMvc;
    private final JsonMapper json;
    private final UserService users;
    private final JdbcRoleAssignmentRepository roles;
    private final DiscussionThreadRepository repository;
    private final EventCapture capture;
    private final String suffix = UUID.randomUUID().toString().substring(0, 8);

    DiscussionApiTest(
            MockMvc mockMvc,
            JsonMapper json,
            UserService users,
            JdbcRoleAssignmentRepository roles,
            DiscussionThreadRepository repository,
            EventCapture capture) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.roles = roles;
        this.repository = repository;
        this.capture = capture;
    }

    @BeforeEach
    void clearEvents() {
        capture.clear();
    }

    @Test
    void commenter_can_crud_threads_and_events_are_published() throws Exception {
        SignedIn owner = owner();
        SignedIn commenter = account("commenter");
        ProjectId projectId = projectId(create(owner, "Discuss"));
        roles.assign(projectId, new UserId(commenter.userId()), ProjectRole.CAN_COMMENT);

        MvcResult created = postJson(
                commenter,
                base(projectId) + "/threads",
                Map.of("entity", ENTITY, "entityType", ENTITY_TYPE, "body", "Hello **world**"));
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        JsonNode threads = read(created);
        assertThat(threads).hasSize(1);
        UUID threadId = UUID.fromString(threads.get(0).path("threadId").asString());
        UUID firstCommentId = UUID.fromString(
                threads.get(0).path("comments").get(0).path("commentId").asString());
        assertThat(threads.get(0).path("status").asString()).isEqualTo("OPEN");
        assertThat(threads.get(0).path("comments").get(0).path("body").asString())
                .isEqualTo("Hello **world**");
        assertThat(threads.get(0).path("comments").get(0).path("renderedBody").asString())
                .contains("<strong>world</strong>");
        assertThat(threads.get(0).path("comments").get(0).path("createdBy").asString())
                .isEqualTo(commenter.userId());

        assertThat(capture.ofType(DiscussionThreadCreatedEvent.class)).hasSize(1);
        assertThat(capture.ofType(CommentPostedEvent.class)).hasSize(1);

        MvcResult listed =
                getJson(commenter, base(projectId) + "/threads?entity=" + ENTITY + "&entityType=" + ENTITY_TYPE);
        assertThat(listed.getResponse().getStatus()).isEqualTo(200);
        assertThat(read(listed)).hasSize(1);

        MvcResult reply =
                postJson(commenter, base(projectId) + "/threads/" + threadId + "/comments", Map.of("body", "Reply"));
        assertThat(reply.getResponse().getStatus())
                .as(reply.getResponse().getContentAsString())
                .isEqualTo(201);
        UUID replyId = UUID.fromString(read(reply).path("commentId").asString());
        assertThat(capture.ofType(CommentPostedEvent.class)).hasSize(2);

        MvcResult edited = putJson(
                commenter,
                base(projectId) + "/threads/" + threadId + "/comments/" + replyId,
                Map.of("body", "Reply edited"));
        assertThat(edited.getResponse().getStatus()).isEqualTo(200);
        assertThat(read(edited).path("body").asString()).isEqualTo("Reply edited");
        assertThat(read(edited).path("updatedAt").isNull()).isFalse();
        assertThat(capture.ofType(CommentUpdatedEvent.class)).hasSize(1);

        assertThat(deletePath(commenter, base(projectId) + "/threads/" + threadId + "/comments/" + replyId)
                        .getResponse()
                        .getStatus())
                .isEqualTo(204);
        assertThat(capture.ofType(CommentDeletedEvent.class)).hasSize(1);

        MvcResult closed =
                putJson(commenter, base(projectId) + "/threads/" + threadId + "/status", Map.of("status", "CLOSED"));
        assertThat(closed.getResponse().getStatus()).isEqualTo(200);
        assertThat(read(closed).path("status").asString()).isEqualTo("CLOSED");
        assertThat(capture.ofType(DiscussionThreadStatusChangedEvent.class)).hasSize(1);

        // BS-19: append to CLOSED does not reopen.
        MvcResult afterClosed = postJson(
                commenter, base(projectId) + "/threads/" + threadId + "/comments", Map.of("body", "Still closed"));
        assertThat(afterClosed.getResponse().getStatus()).isEqualTo(201);
        assertThat(repository.findThread(threadId).orElseThrow().status()).isEqualTo(DiscussionStatus.CLOSED);

        // Empty-thread policy: leave the thread when all comments are deleted.
        assertThat(deletePath(commenter, base(projectId) + "/threads/" + threadId + "/comments/" + firstCommentId)
                        .getResponse()
                        .getStatus())
                .isEqualTo(204);
        UUID closedReplyId = UUID.fromString(read(afterClosed).path("commentId").asString());
        assertThat(deletePath(commenter, base(projectId) + "/threads/" + threadId + "/comments/" + closedReplyId)
                        .getResponse()
                        .getStatus())
                .isEqualTo(204);
        assertThat(repository.findThread(threadId)).isPresent();
        assertThat(repository.findThread(threadId).orElseThrow().comments()).isEmpty();

        MvcResult entities = getJson(commenter, base(projectId) + "/commented-entities?page=0&size=10");
        assertThat(entities.getResponse().getStatus()).isEqualTo(200);
        // Empty thread alone does not count as a commented entity (repository requires ≥1 comment).
        assertThat(read(entities).path("entities")).isEmpty();
        assertThat(read(entities).path("total").asLong()).isZero();
    }

    @Test
    void viewer_without_comment_actions_gets_403_and_non_author_edit_delete_forbidden() throws Exception {
        SignedIn owner = owner();
        SignedIn viewer = account("viewer");
        SignedIn other = account("other");
        ProjectId projectId = projectId(create(owner, "DiscussAcl"));
        roles.assign(projectId, new UserId(viewer.userId()), ProjectRole.CAN_VIEW);
        roles.assign(projectId, new UserId(other.userId()), ProjectRole.CAN_COMMENT);

        MvcResult created = postJson(
                owner,
                base(projectId) + "/threads",
                Map.of("entity", ENTITY, "entityType", ENTITY_TYPE, "body", "Owner note"));
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        UUID threadId = UUID.fromString(read(created).get(0).path("threadId").asString());
        UUID commentId = UUID.fromString(
                read(created).get(0).path("comments").get(0).path("commentId").asString());

        assertThat(getJson(viewer, base(projectId) + "/threads?entity=" + ENTITY + "&entityType=" + ENTITY_TYPE)
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
        assertThat(getJson(viewer, base(projectId) + "/commented-entities")
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
        assertThat(postJson(
                                viewer,
                                base(projectId) + "/threads",
                                Map.of("entity", ENTITY, "entityType", ENTITY_TYPE, "body", "nope"))
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);

        assertThat(putJson(
                                other,
                                base(projectId) + "/threads/" + threadId + "/comments/" + commentId,
                                Map.of("body", "hijack"))
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
        assertThat(deletePath(other, base(projectId) + "/threads/" + threadId + "/comments/" + commentId)
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
    }

    private String base(ProjectId projectId) {
        return "/api/projects/" + projectId + "/discussions";
    }

    private SignedIn owner() throws Exception {
        return account("owner", "PROJECT_CREATOR");
    }

    private SignedIn account(String role, String... appRoles) throws Exception {
        String userId = "p676-" + role + "-" + suffix;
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
        return postJson(user, "/api/projects", new CreateProject(name, "Discussions", null));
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

    private MvcResult deletePath(SignedIn user, String path) throws Exception {
        return send(user, delete(path));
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
        void onThreadCreated(DiscussionThreadCreatedEvent event) {
            events.add(event);
        }

        @EventListener
        void onCommentPosted(CommentPostedEvent event) {
            events.add(event);
        }

        @EventListener
        void onCommentUpdated(CommentUpdatedEvent event) {
            events.add(event);
        }

        @EventListener
        void onCommentDeleted(CommentDeletedEvent event) {
            events.add(event);
        }

        @EventListener
        void onStatusChanged(DiscussionThreadStatusChangedEvent event) {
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
