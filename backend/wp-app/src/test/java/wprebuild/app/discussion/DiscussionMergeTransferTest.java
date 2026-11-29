package wprebuild.app.discussion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.UserService;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.testsupport.TestOntologies;

/** BS-13 / P6-79: DELETE merge retargets discussion threads; DEPRECATE does not. */
@DatabaseTest
@AutoConfigureMockMvc
@Transactional
class DiscussionMergeTransferTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String WH = "http://example.org/wp-test/warehouse#";

    private static final String DOCK = WH + "Dock";

    private static final String LOCATION = WH + "Location";

    private final MockMvc mockMvc;

    private final JsonMapper json;

    private final UserService users;

    private final DiscussionThreadRepository threads;

    DiscussionMergeTransferTest(
            MockMvc mockMvc, JsonMapper json, UserService users, DiscussionThreadRepository threads) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.threads = threads;
    }

    @Test
    void delete_merge_moves_threads_to_target() throws Exception {
        account("owner", "PROJECT_CREATOR");
        SignedIn owner = login("owner");
        ProjectId projectId = uploadWarehouse(owner);
        UUID threadId = seedThread(projectId, DOCK, "about dock");

        MvcResult merged = merge(owner, projectId, List.of(DOCK), LOCATION, "DELETE_MERGED_ENTITY", "delete merge");
        assertThat(merged.getResponse().getStatus())
                .as(merged.getResponse().getContentAsString())
                .isEqualTo(200);
        assertThat(read(merged).path("revision").asLong()).isPositive();

        assertThat(threads.findThreadsByEntity(projectId, DOCK, "CLASS")).isEmpty();
        List<DiscussionThread> onTarget = threads.findThreadsByEntity(projectId, LOCATION, "CLASS");
        assertThat(onTarget).hasSize(1);
        assertThat(onTarget.getFirst().threadId()).isEqualTo(threadId);
        assertThat(onTarget.getFirst().entityIri()).isEqualTo(LOCATION);
    }

    @Test
    void deprecate_merge_keeps_threads_on_source() throws Exception {
        account("owner", "PROJECT_CREATOR");
        SignedIn owner = login("owner");
        ProjectId projectId = uploadWarehouse(owner);
        UUID threadId = seedThread(projectId, DOCK, "stays on dock");

        MvcResult merged =
                merge(owner, projectId, List.of(DOCK), LOCATION, "DEPRECATE_MERGED_ENTITY", "deprecate merge");
        assertThat(merged.getResponse().getStatus())
                .as(merged.getResponse().getContentAsString())
                .isEqualTo(200);
        assertThat(read(merged).path("revision").asLong()).isPositive();

        List<DiscussionThread> onSource = threads.findThreadsByEntity(projectId, DOCK, "CLASS");
        assertThat(onSource).hasSize(1);
        assertThat(onSource.getFirst().threadId()).isEqualTo(threadId);
        assertThat(threads.findThreadsByEntity(projectId, LOCATION, "CLASS")).isEmpty();
    }

    @Test
    void delete_merge_succeeds_when_source_has_no_threads() throws Exception {
        account("owner", "PROJECT_CREATOR");
        SignedIn owner = login("owner");
        ProjectId projectId = uploadWarehouse(owner);

        MvcResult merged = merge(owner, projectId, List.of(DOCK), LOCATION, "DELETE_MERGED_ENTITY", "no discussions");
        assertThat(merged.getResponse().getStatus())
                .as(merged.getResponse().getContentAsString())
                .isEqualTo(200);
        assertThat(read(merged).path("revision").asLong()).isPositive();
        assertThat(threads.findThreadsByEntity(projectId, LOCATION, "CLASS")).isEmpty();
    }

    private UUID seedThread(ProjectId projectId, String entityIri, String body) {
        UUID threadId = UUID.randomUUID();
        Instant created = Instant.parse("2024-06-01T12:00:00Z");
        DiscussionComment comment = new DiscussionComment(
                UUID.randomUUID(),
                threadId,
                new UserId("owner"),
                created,
                Optional.empty(),
                body,
                "<p>" + body + "</p>",
                0);
        threads.saveThread(
                new DiscussionThread(threadId, projectId, entityIri, "CLASS", DiscussionStatus.OPEN, List.of(comment)));
        return threadId;
    }

    private ProjectId uploadWarehouse(SignedIn owner) throws Exception {
        Path file = TestOntologies.dir().resolve("warehouse-sample.ttl");
        MockMultipartFile part = new MockMultipartFile(
                "file", file.getFileName().toString(), "application/octet-stream", Files.readAllBytes(file));
        MvcResult created = mockMvc.perform(multipart("/api/projects/upload")
                        .file(part)
                        .param("name", "Warehouse")
                        .param("description", "sample")
                        .session(owner.session())
                        .cookie(owner.csrf())
                        .header(CSRF_HEADER, owner.csrf().getValue()))
                .andReturn();
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        return ProjectId.of(read(created).path("projectId").asString());
    }

    private MvcResult merge(
            SignedIn user,
            ProjectId projectId,
            List<String> sources,
            String target,
            String treatment,
            String description)
            throws Exception {
        return mockMvc.perform(post("/api/projects/" + projectId + "/entities/merge")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new MergeBody(sources, target, treatment, description)))
                        .session(user.session())
                        .cookie(user.csrf())
                        .header(CSRF_HEADER, user.csrf().getValue()))
                .andReturn();
    }

    private void account(String userId, String... appRoles) {
        users.create(userId, userId, userId + "@example.com", PASSWORD, List.of(appRoles));
    }

    private SignedIn login(String username) throws Exception {
        MockHttpSession session = new MockHttpSession();
        Cookie csrf = csrfCookie(session);
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .cookie(csrf)
                        .header(CSRF_HEADER, csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new Login(username, PASSWORD))))
                .andReturn();
        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        return new SignedIn(session, csrfAfter(login, csrf));
    }

    private Cookie csrfCookie(MockHttpSession session) throws Exception {
        MvcResult primed = mockMvc.perform(get("/api/auth/me").session(session)).andReturn();
        Cookie csrf = primed.getResponse().getCookie(CSRF_COOKIE);
        assertThat(csrf).isNotNull();
        return csrf;
    }

    private static Cookie csrfAfter(MvcResult result, Cookie previous) {
        Cookie updated = result.getResponse().getCookie(CSRF_COOKIE);
        return updated == null ? previous : updated;
    }

    private JsonNode read(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private record SignedIn(MockHttpSession session, Cookie csrf) {}

    private record Login(String username, String password) {}

    private record MergeBody(List<String> sources, String target, String treatment, String description) {}
}
