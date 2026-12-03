package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.TestConstructor.AutowireMode;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.UserService;
import wprebuild.app.events.ProjectEventHub;
import wprebuild.app.support.TestcontainersConfiguration;
import wprebuild.kernel.id.ProjectId;

/**
 * Tag domain events reach ProjectEventHub over SSE and long poll (BS-24, P6-96).
 *
 * <p>Non-revision events reuse the project head as {@code revNo}; a waiter parked at that head must
 * still wake when entity tags change.
 *
 * <p>GateGuard facts: called by Surefire via P6-96 acceptance {@code TagEventsTest}; Glob found
 * none; no data files; user asked 完成下一个任务卡.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestPropertySource(
        properties = {
            "wp.data-dir=${java.io.tmpdir}/webprotege-rebuild-test",
            "wp.events.buffer-size=2",
            "server.shutdown=immediate"
        })
@TestConstructor(autowireMode = AutowireMode.ALL)
class TagEventsTest {

    private static final String PASSWORD = "correct-password";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String ENTITY = "http://example.org/AminoAcid";

    private static final String ENTITY_TYPE = "CLASS";

    @LocalServerPort
    private int port;

    private final JsonMapper json;

    private final UserService users;

    private final ProjectEventHub hub;

    private final List<AutoCloseable> open = new ArrayList<>();

    TagEventsTest(JsonMapper json, UserService users, ProjectEventHub hub) {
        this.json = json;
        this.users = users;
        this.hub = hub;
    }

    @AfterEach
    void closeClients() throws Exception {
        for (AutoCloseable client : open) {
            client.close();
        }
    }

    @Test
    void replacing_catalogue_emits_project_tags_changed_on_sse_with_head_rev_no() throws Exception {
        Api owner = owner();
        ProjectId projectId = createProject(owner);
        long head = headRevision(owner, projectId);
        try (SseStream stream = owner.events(projectId, null)) {
            HttpResponse<String> replaced =
                    owner.put("/api/projects/" + projectId + "/tags", List.of(tag("Keep", "#111111", "#eeeeee")));
            assertThat(replaced.statusCode()).as(replaced.body()).isEqualTo(200);
            JsonNode catalogue = json.readTree(replaced.body());
            String keepId = catalogue.get(0).path("tagId").asString();

            List<SseFrame> frames = stream.collectUntilQuiet(Duration.ofSeconds(5), Duration.ofMillis(400));
            assertThat(frames).extracting(SseFrame::event).contains("ProjectTagsChanged");

            JsonNode body = frameData(frames, "ProjectTagsChanged");
            assertThat(body.path("revNo").asLong()).isEqualTo(head);
            assertThat(body.path("tags")).hasSize(1);
            assertThat(body.path("tags").get(0).path("tagId").asString()).isEqualTo(keepId);
            assertThat(body.path("tags").get(0).path("label").asString()).isEqualTo("Keep");
            assertThat(body.path("tags").get(0).path("color").asString()).isEqualTo("#111111");
            assertThat(body.path("tags").get(0).path("backgroundColor").asString())
                    .isEqualTo("#eeeeee");
            assertThat(body.path("tags").get(0).path("criteria").isMissingNode())
                    .isTrue();
        }
    }

    @Test
    void updating_entity_tags_emits_entity_tags_changed_on_sse_with_head_rev_no() throws Exception {
        Api owner = owner();
        ProjectId projectId = createProject(owner);
        JsonNode catalogue =
                json.readTree(owner.put("/api/projects/" + projectId + "/tags", List.of(tag("A", null, null)))
                        .body());
        String tagId = catalogue.get(0).path("tagId").asString();
        long head = headRevision(owner, projectId);

        try (SseStream stream = owner.events(projectId, null)) {
            HttpResponse<String> updated = owner.put(
                    "/api/projects/" + projectId + "/tags/entity",
                    Map.of("entity", ENTITY, "entityType", ENTITY_TYPE, "from", List.of(), "to", List.of(tagId)));
            assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);

            List<SseFrame> frames = stream.collectUntilQuiet(Duration.ofSeconds(5), Duration.ofMillis(400));
            assertThat(frames).extracting(SseFrame::event).contains("EntityTagsChanged");

            JsonNode body = frameData(frames, "EntityTagsChanged");
            assertThat(body.path("revNo").asLong()).isEqualTo(head);
            assertThat(body.path("entity").path("iri").asString()).isEqualTo(ENTITY);
            assertThat(body.path("entity").path("entityType").asString()).isEqualTo(ENTITY_TYPE);
            assertThat(body.path("tags")).hasSize(1);
            assertThat(body.path("tags").get(0).path("tagId").asString()).isEqualTo(tagId);
            assertThat(body.path("tags").get(0).path("label").asString()).isEqualTo("A");
        }
    }

    @Test
    void dropping_used_catalogue_tag_emits_project_and_entity_tag_events() throws Exception {
        Api owner = owner();
        ProjectId projectId = createProject(owner);
        JsonNode created = json.readTree(owner.put(
                        "/api/projects/" + projectId + "/tags",
                        List.of(tag("Keep", null, null), tag("Drop", null, null)))
                .body());
        String keepId = idOf(created, "Keep");
        String dropId = idOf(created, "Drop");
        assertThat(owner.put(
                                "/api/projects/" + projectId + "/tags/entity",
                                Map.of(
                                        "entity",
                                        ENTITY,
                                        "entityType",
                                        ENTITY_TYPE,
                                        "from",
                                        List.of(),
                                        "to",
                                        List.of(keepId, dropId)))
                        .statusCode())
                .isEqualTo(200);
        long head = headRevision(owner, projectId);

        try (SseStream stream = owner.events(projectId, null)) {
            Map<String, Object> keep = tag("Keep", null, null);
            keep.put("tagId", keepId);
            HttpResponse<String> replaced = owner.put("/api/projects/" + projectId + "/tags", List.of(keep));
            assertThat(replaced.statusCode()).as(replaced.body()).isEqualTo(200);

            List<SseFrame> frames = stream.collectUntilQuiet(Duration.ofSeconds(5), Duration.ofMillis(400));
            assertThat(frames).extracting(SseFrame::event).contains("ProjectTagsChanged", "EntityTagsChanged");

            JsonNode projectEvent = frameData(frames, "ProjectTagsChanged");
            assertThat(projectEvent.path("revNo").asLong()).isEqualTo(head);
            assertThat(projectEvent.path("tags")).hasSize(1);
            assertThat(projectEvent.path("tags").get(0).path("tagId").asString())
                    .isEqualTo(keepId);

            JsonNode entityEvent = frameData(frames, "EntityTagsChanged");
            assertThat(entityEvent.path("revNo").asLong()).isEqualTo(head);
            assertThat(entityEvent.path("entity").path("iri").asString()).isEqualTo(ENTITY);
            assertThat(entityEvent.path("tags")).hasSize(1);
            assertThat(entityEvent.path("tags").get(0).path("tagId").asString()).isEqualTo(keepId);
            assertThat(entityEvent.path("tags").get(0).path("label").asString()).isEqualTo("Keep");
        }
    }

    @Test
    void long_poll_at_head_receives_entity_tags_changed() throws Exception {
        Api owner = owner();
        ProjectId projectId = createProject(owner);
        JsonNode catalogue =
                json.readTree(owner.put("/api/projects/" + projectId + "/tags", List.of(tag("Poll", null, null)))
                        .body());
        String tagId = catalogue.get(0).path("tagId").asString();
        long head = headRevision(owner, projectId);
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Future<HttpResponse<String>> pending = pool.submit(
                    () -> owner.get("/api/projects/" + projectId + "/events/poll?after=" + head + "&timeout=25"));
            awaitParked(projectId);
            HttpResponse<String> updated = owner.put(
                    "/api/projects/" + projectId + "/tags/entity",
                    Map.of("entity", ENTITY, "entityType", ENTITY_TYPE, "from", List.of(), "to", List.of(tagId)));
            assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);

            HttpResponse<String> poll = pending.get(10, TimeUnit.SECONDS);
            assertThat(poll.statusCode()).as(poll.body()).isEqualTo(200);
            JsonNode body = json.readTree(poll.body());
            List<String> types = new ArrayList<>();
            body.forEach(node -> types.add(node.path("type").asString()));
            assertThat(types).contains("EntityTagsChanged");
            JsonNode event = body.get(0);
            for (JsonNode node : body) {
                if ("EntityTagsChanged".equals(node.path("type").asString())) {
                    event = node;
                    break;
                }
            }
            assertThat(event.path("revNo").asLong()).isEqualTo(head);
            assertThat(event.path("tags").get(0).path("tagId").asString()).isEqualTo(tagId);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void long_poll_at_head_receives_catalogue_strip_pair() throws Exception {
        // GateGuard facts: Surefire TagEventsTest via P6-96; existing test file; no data files;
        // user asked 完成下一个任务卡. Covers java-reviewer HIGH: strip batch in one hub.publish.
        Api owner = owner();
        ProjectId projectId = createProject(owner);
        JsonNode created = json.readTree(owner.put(
                        "/api/projects/" + projectId + "/tags",
                        List.of(tag("Keep", null, null), tag("Drop", null, null)))
                .body());
        String keepId = idOf(created, "Keep");
        String dropId = idOf(created, "Drop");
        assertThat(owner.put(
                                "/api/projects/" + projectId + "/tags/entity",
                                Map.of(
                                        "entity",
                                        ENTITY,
                                        "entityType",
                                        ENTITY_TYPE,
                                        "from",
                                        List.of(),
                                        "to",
                                        List.of(keepId, dropId)))
                        .statusCode())
                .isEqualTo(200);
        long head = headRevision(owner, projectId);
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Future<HttpResponse<String>> pending = pool.submit(
                    () -> owner.get("/api/projects/" + projectId + "/events/poll?after=" + head + "&timeout=25"));
            awaitParked(projectId);
            Map<String, Object> keep = tag("Keep", null, null);
            keep.put("tagId", keepId);
            HttpResponse<String> replaced = owner.put("/api/projects/" + projectId + "/tags", List.of(keep));
            assertThat(replaced.statusCode()).as(replaced.body()).isEqualTo(200);

            HttpResponse<String> poll = pending.get(10, TimeUnit.SECONDS);
            assertThat(poll.statusCode()).as(poll.body()).isEqualTo(200);
            JsonNode body = json.readTree(poll.body());
            List<String> types = new ArrayList<>();
            body.forEach(node -> types.add(node.path("type").asString()));
            assertThat(types).containsExactly("ProjectTagsChanged", "EntityTagsChanged");
            assertThat(body.get(0).path("revNo").asLong()).isEqualTo(head);
            assertThat(body.get(1).path("revNo").asLong()).isEqualTo(head);
            assertThat(body.get(1).path("tags")).hasSize(1);
            assertThat(body.get(1).path("tags").get(0).path("tagId").asString()).isEqualTo(keepId);
        } finally {
            pool.shutdownNow();
        }
    }

    private JsonNode frameData(List<SseFrame> frames, String type) throws Exception {
        for (SseFrame frame : frames) {
            if (type.equals(frame.event())) {
                return json.readTree(frame.data());
            }
        }
        throw new AssertionError("missing SSE event " + type + " in " + frames);
    }

    private void awaitParked(ProjectId projectId) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (hub.parkedPolls(projectId) > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("long poll was not parked");
    }

    private long headRevision(Api owner, ProjectId projectId) throws Exception {
        HttpResponse<String> response = owner.get("/api/projects/" + projectId + "/revisions?page=0&size=1");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        JsonNode revisions = json.readTree(response.body()).path("revisions");
        assertThat(revisions).isNotEmpty();
        return revisions.get(0).path("revNo").asLong();
    }

    private Api owner() throws Exception {
        String userId = "p696-owner-" + UUID.randomUUID().toString().substring(0, 8);
        users.create(userId, userId, userId + "@example.com", PASSWORD, List.of("PROJECT_CREATOR"));
        Api api = new Api(userId);
        open.add(api);
        api.login();
        return api;
    }

    private ProjectId createProject(Api owner) throws Exception {
        HttpResponse<String> created = owner.post("/api/projects", Map.of("name", "Tags", "description", "SSE"));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return ProjectId.of(json.readTree(created.body()).path("projectId").asString());
    }

    private static Map<String, Object> tag(String label, String color, String background) {
        Map<String, Object> tag = new LinkedHashMap<>();
        tag.put("label", label);
        tag.put("description", "");
        if (color != null) {
            tag.put("color", color);
        }
        if (background != null) {
            tag.put("backgroundColor", background);
        }
        tag.put("criteria", List.of());
        return tag;
    }

    private static String idOf(JsonNode catalogue, String label) {
        for (JsonNode tag : catalogue) {
            if (label.equals(tag.path("label").asString())) {
                return tag.path("tagId").asString();
            }
        }
        throw new AssertionError("missing tag " + label);
    }

    private final class Api implements AutoCloseable {

        private final String userId;

        private final HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        private final Map<String, String> cookies = new LinkedHashMap<>();

        private Api(String userId) {
            this.userId = userId;
        }

        private void login() throws Exception {
            send(request("/api/auth/me").GET());
            HttpResponse<String> logged = post("/api/auth/login", Map.of("username", userId, "password", PASSWORD));
            assertThat(logged.statusCode()).as(logged.body()).isEqualTo(200);
        }

        private HttpResponse<String> get(String path) throws Exception {
            return send(request(path).GET().timeout(Duration.ofSeconds(30)));
        }

        private HttpResponse<String> post(String path, Object body) throws Exception {
            return send(request(path)
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header(CSRF_HEADER, csrf())
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))));
        }

        private HttpResponse<String> put(String path, Object body) throws Exception {
            return send(request(path)
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header(CSRF_HEADER, csrf())
                    .PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))));
        }

        private SseStream events(ProjectId projectId, String lastEventId) throws Exception {
            HttpRequest.Builder builder = request("/api/projects/" + projectId + "/events")
                    .header("Accept", "text/event-stream")
                    .GET();
            if (lastEventId != null) {
                builder.header("Last-Event-ID", lastEventId);
            }
            HttpResponse<InputStream> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            store(response);
            if (response.statusCode() != 200) {
                String body = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
                response.body().close();
                throw new AssertionError("sse status " + response.statusCode() + " " + body);
            }
            SseStream stream = new SseStream(response.body());
            open.add(stream);
            return stream;
        }

        private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            store(response);
            return response;
        }

        private HttpRequest.Builder request(String path) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
            if (!cookies.isEmpty()) {
                builder.header(
                        "Cookie",
                        cookies.entrySet().stream()
                                .map(entry -> entry.getKey() + "=" + entry.getValue())
                                .reduce((left, right) -> left + "; " + right)
                                .orElseThrow());
            }
            return builder;
        }

        private void store(HttpResponse<?> response) {
            for (String header : response.headers().allValues("set-cookie")) {
                String pair = header.split(";", 2)[0];
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    cookies.put(
                            pair.substring(0, eq).strip(),
                            pair.substring(eq + 1).strip());
                }
            }
        }

        private String csrf() {
            String token = cookies.get("XSRF-TOKEN");
            assertThat(token).isNotBlank();
            return token;
        }

        @Override
        public void close() {
            // cookies only
        }
    }

    private static final class SseStream implements AutoCloseable {

        private final InputStream raw;

        private final BufferedReader reader;

        private final AtomicBoolean closed = new AtomicBoolean();

        private SseStream(InputStream raw) {
            this.raw = raw;
            this.reader = new BufferedReader(new InputStreamReader(raw, StandardCharsets.UTF_8));
        }

        private List<SseFrame> collectUntilQuiet(Duration overall, Duration quiet) throws Exception {
            List<SseFrame> frames = new ArrayList<>();
            long deadline = System.nanoTime() + overall.toNanos();
            long quietDeadline = System.nanoTime() + quiet.toNanos();
            String event = null;
            String id = null;
            StringBuilder data = new StringBuilder();
            while (System.nanoTime() < deadline) {
                if (reader.ready()) {
                    String line = reader.readLine();
                    if (line == null) {
                        break;
                    }
                    quietDeadline = System.nanoTime() + quiet.toNanos();
                    if (line.isEmpty()) {
                        if (event != null || data.length() > 0) {
                            frames.add(new SseFrame(event, id, data.toString()));
                        }
                        event = null;
                        id = null;
                        data.setLength(0);
                        continue;
                    }
                    if (line.startsWith("event:")) {
                        event = line.substring(6).strip();
                    } else if (line.startsWith("id:")) {
                        id = line.substring(3).strip();
                    } else if (line.startsWith("data:")) {
                        if (data.length() > 0) {
                            data.append('\n');
                        }
                        data.append(line.substring(5).strip());
                    }
                } else if (!frames.isEmpty() && System.nanoTime() >= quietDeadline) {
                    break;
                } else {
                    Thread.sleep(20);
                }
            }
            return frames;
        }

        @Override
        public void close() throws IOException {
            if (closed.compareAndSet(false, true)) {
                raw.close();
            }
        }
    }

    private record SseFrame(String event, String id, String data) {}
}
