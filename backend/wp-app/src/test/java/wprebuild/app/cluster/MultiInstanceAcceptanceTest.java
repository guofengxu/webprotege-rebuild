package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.Filter;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import wprebuild.app.WpApplication;
import wprebuild.app.events.ProjectEventHub;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.app.web.security.ApiKeyAuthenticationFilter;
import wprebuild.app.web.security.DeletedAccountFilter;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.testsupport.TestOntologies;

/**
 * Two clustered instances covering P10 session, forwarding, events, MCP, admin, drain, and crash.
 *
 * <p>GateGuard facts: Surefire {@code MultiInstanceAcceptanceTest} via
 * tasks/P10/P10-12-multi-instance-acceptance.md lines 26–56; Testcontainers PostgreSQL, two
 * {@code WpApplication} contexts, cookie sessions, and no nginx; user asked {@code 完成
 * P10-12-multi-instance-acceptance}.
 */
@Testcontainers
class MultiInstanceAcceptanceTest {

    private static final Logger log = LoggerFactory.getLogger(MultiInstanceAcceptanceTest.class);

    private static final String ADMIN = "admin";
    private static final String ADMIN_PASSWORD = "admin-password";
    private static final String USER_PASSWORD = "user-password-12";
    private static final String THING = "http://www.w3.org/2002/07/owl#Thing";
    private static final String COMMENT = "http://www.w3.org/2000/01/rdf-schema#comment";
    private static final String XSD_STRING = "http://www.w3.org/2001/XMLSchema#string";
    private static final String CSRF_HEADER = "X-XSRF-TOKEN";
    private static final Duration LEASE_TTL = Duration.ofSeconds(6);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    private final List<String> timings = new ArrayList<>();

    @Test
    @Timeout(value = 12, unit = TimeUnit.MINUTES)
    void two_instances_cover_session_forwarding_events_mcp_admin_drain_crash_and_upload() throws Exception {
        Path dataA = Files.createTempDirectory("wp-p10-12-a-");
        Path dataB = Files.createTempDirectory("wp-p10-12-b-");
        final Node a = start("a", dataA, true, "graceful");
        final Node b;
        try {
            b = start("b", dataB, true, "graceful");
        } catch (RuntimeException | Error startup) {
            closeQuietly(a);
            throw startup;
        }
        Node crashed = null;
        AtomicInteger drainRetries = new AtomicInteger();
        AtomicInteger unknown502 = new AtomicInteger();
        try {
            waitUntil(
                    () -> a.context.getBean(ClusterListener.class).connected()
                            && b.context.getBean(ClusterListener.class).connected(),
                    Duration.ofSeconds(15));
            CookieJar adminJar = new CookieJar();
            Api adminA = new Api(a.port, adminJar);
            Api adminB = new Api(b.port, adminJar);

            timed("1-session", () -> {
                assertRoutingBeforeSessionAndSecurity(a.context);
                assertRoutingBeforeSessionAndSecurity(b.context);
                adminA.login(ADMIN, ADMIN_PASSWORD);
                Exchange me = adminB.get("/api/auth/me");
                assertThat(me.status()).as(me.body()).isEqualTo(200);
                assertThat(JSON.readTree(me.body()).path("userId").asString()).isEqualTo(ADMIN);

                String forwardProbe = createProject(adminA, "unauth-probe");
                assertThat(holderInstance(forwardProbe)).isEqualTo(instanceId(a));
                LeaseSnapshot before = lease(forwardProbe);
                Exchange unauthenticated = new Api(b.port, new CookieJar()).get("/api/projects/" + forwardProbe);
                assertThat(unauthenticated.status()).as(unauthenticated.body()).isEqualTo(401);
                LeaseSnapshot after = lease(forwardProbe);
                assertThat(after.instanceId()).isEqualTo(before.instanceId());
                assertThat(after.epoch()).isEqualTo(before.epoch());
                return null;
            });

            String projectP = timed("2-forward", () -> {
                String id = createProject(adminA, "held-p");
                createEntity(adminA, id, "FwdSeed");
                assertThat(holderInstance(id)).isEqualTo(instanceId(a));
                double loadedBefore = loaded(b);
                assertSameProjectViews(adminA, adminB, id, "FwdSeed");
                String edited = createEntity(adminB, id, "FwdEdited");
                putComment(adminB, id, edited, "forward-note");
                assertSameProjectViews(adminA, adminB, id, "FwdEdited");
                assertThat(loaded(b)).isEqualTo(0d).isEqualTo(loadedBefore);
                assertThat(b.context.getBean(ProjectRuntimeRegistry.class).peek(ProjectId.of(id)))
                        .isEmpty();

                String sessionProject = createProject(adminB, "session-on-b");
                assertThat(holderInstance(sessionProject)).isEqualTo(instanceId(b));
                String sessionIri = createEntity(adminB, sessionProject, "SessionClass");
                putComment(adminB, sessionProject, sessionIri, "session-note");
                JsonNode frame = JSON.readTree(
                        adminB.get("/api/projects/" + sessionProject + "/frames/class", Map.of("iri", sessionIri))
                                .requireOk()
                                .body());
                assertThat(lexicals(frame.path("annotations"))).contains("session-note");
                return id;
            });

            timed("3-events", () -> {
                try (SseStream sse = sse(b.port, projectP, adminJar, null)) {
                    createEntity(adminA, projectP, "FromA");
                    SseFrame frame = sse.awaitContaining(Duration.ofSeconds(8), "FromA");
                    assertThat(frame.event()).isNotEqualTo("resync");
                }
                long after = head(adminB, projectP);
                HttpClient pollClient = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(5))
                        .build();
                var pollResult = new java.util.concurrent.CompletableFuture<HttpResponse<String>>();
                Thread poller = Thread.ofVirtual().name("wp-p10-12-poll").start(() -> {
                    try {
                        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                                        + b.port
                                        + "/api/projects/"
                                        + projectP
                                        + "/events/poll?after="
                                        + after
                                        + "&timeout=25"))
                                .timeout(Duration.ofSeconds(30))
                                .header(HttpHeaders.COOKIE, adminJar.header())
                                .GET()
                                .build();
                        pollResult.complete(pollClient.send(request, HttpResponse.BodyHandlers.ofString()));
                    } catch (Exception failure) {
                        pollResult.completeExceptionally(failure);
                    }
                });
                try {
                    Thread.sleep(400);
                    createEntity(adminA, projectP, "PollFromA");
                    HttpResponse<String> poll = pollResult.get(8, TimeUnit.SECONDS);
                    assertThat(poll.statusCode()).isEqualTo(200);
                    assertThat(poll.body()).contains("PollFromA");
                } finally {
                    poller.join(2_000);
                    pollClient.close();
                }
                return null;
            });

            timed("4-mcp", () -> {
                String mcpProject = createProject(adminA, "mcp-p");
                createEntity(adminA, mcpProject, "McpSeed");
                assertThat(holderInstance(mcpProject)).isEqualTo(instanceId(a));
                String apiKey = issueApiKey(adminA);
                JsonNode search = searchEntities(b.port, apiKey, mcpProject, "McpSeed");
                assertThat(displayNames(search)).anyMatch(name -> name.contains("McpSeed"));
                JsonNode proposed = proposeCreate(b.port, apiKey, mcpProject, "McpProposed");
                String proposalId = proposed.path("result").path("proposalId").asString();
                assertThat(proposalId).isNotBlank();
                Exchange approved = adminB.post(
                        "/api/projects/" + mcpProject + "/proposals/" + proposalId + "/approve",
                        Map.of("expectedHead", head(adminB, mcpProject)));
                assertThat(approved.status()).as(approved.body()).isEqualTo(200);
                assertThat(JSON.readTree(approved.body()).path("status").asString())
                        .isEqualTo("APPLIED");
                assertThat(revisions(adminB, mcpProject).toString()).contains("McpProposed");
                assertThat(b.context.getBean(ProjectRuntimeRegistry.class).peek(ProjectId.of(mcpProject)))
                        .isEmpty();
                return null;
            });

            timed("5-delete-user", () -> {
                String userId = "u-" + UUID.randomUUID().toString().substring(0, 8);
                Exchange createdUser = adminA.post(
                        "/api/admin/users",
                        Map.of(
                                "userId",
                                userId,
                                "displayName",
                                userId,
                                "email",
                                userId + "@example.com",
                                "initialPassword",
                                USER_PASSWORD));
                assertThat(createdUser.status()).as(createdUser.body()).isEqualTo(201);
                String watched = createProject(adminA, "delete-p");
                Exchange granted =
                        adminA.put("/api/projects/" + watched + "/members/" + userId, Map.of("role", "CAN_VIEW"));
                assertThat(granted.status()).as(granted.body()).isEqualTo(200);

                CookieJar userOnA = new CookieJar();
                CookieJar userOnB = new CookieJar();
                new Api(a.port, userOnA).login(userId, USER_PASSWORD);
                new Api(b.port, userOnB).login(userId, USER_PASSWORD);
                assertThat(userOnA.get("JSESSIONID")).isNotEqualTo(userOnB.get("JSESSIONID"));

                try (SseStream sse = sse(a.port, watched, userOnA, null)) {
                    waitUntil(
                            () -> a.context
                                    .getBean(ProjectEventHub.class)
                                    .subscribers(ProjectId.of(watched))
                                    .contains(new UserId(userId)),
                            Duration.ofSeconds(8));
                    Exchange deleted = adminB.delete("/api/admin/users/" + userId);
                    assertThat(deleted.status()).as(deleted.body()).isEqualTo(204);
                    sse.awaitClose(Duration.ofSeconds(5));
                }
                assertThat(new Api(a.port, userOnA).get("/api/auth/me").status())
                        .isEqualTo(401);
                assertThat(new Api(b.port, userOnB).get("/api/auth/me").status())
                        .isEqualTo(401);
                waitUntil(
                        () -> a.context.getBean(DeletedAccountFilter.class).isMarkedDeleted(new UserId(userId)),
                        Duration.ofSeconds(5));
                return null;
            });

            timed("6-planned-transfer", () -> {
                String moving = createProject(adminA, "drain-p");
                List<String> confirmed = new ArrayList<>();
                confirmed.add("DrainSeed");
                createEntity(adminA, moving, "DrainSeed");
                long firstHead = head(adminB, moving);
                DrainState drain = a.context.getBean(DrainState.class);
                try (SseStream live = sse(b.port, moving, adminJar, null)) {
                    confirmed.add("DrainLive");
                    createEntityWithRetry(adminB, moving, "DrainLive", drainRetries, unknown502);
                    CompletableFuture<Void> closing = new CompletableFuture<>();
                    Thread.ofVirtual().name("wp-p10-12-drain").start(() -> {
                        try {
                            a.context.close();
                            closing.complete(null);
                        } catch (Throwable failure) {
                            closing.completeExceptionally(failure);
                        }
                    });
                    waitUntil(drain::draining, Duration.ofSeconds(15));
                    for (int i = 0; i < 6; i++) {
                        String name = "DrainMove-" + i;
                        createEntityWithRetry(adminB, moving, name, drainRetries, unknown502);
                        confirmed.add(name);
                    }
                    closing.get(90, TimeUnit.SECONDS);
                    live.awaitClose(Duration.ofSeconds(15));
                }
                try (SseStream again = sse(b.port, moving, adminJar, "1")) {
                    SseFrame resync = again.awaitNamed(Duration.ofSeconds(8));
                    assertThat(resync.event()).isEqualTo("resync");
                }
                awaitHolder(adminB, moving, instanceId(b), Duration.ofSeconds(15));
                JsonNode history = revisions(adminB, moving);
                assertConsecutiveRevisions(history, firstHead);
                for (String name : confirmed) {
                    assertThat(history.toString()).containsOnlyOnce("Created class " + name);
                }
                log.info("planned-transfer retries={} unknown502={}", drainRetries.get(), unknown502.get());
                return null;
            });

            Path dataCrash = Files.createTempDirectory("wp-p10-12-a2-");
            crashed = start("a2", dataCrash, true, "immediate");
            Node owner = crashed;
            timed("7-8-crash-and-upload", () -> {
                Api crashAdmin = new Api(owner.port, adminJar);
                String projectQ = createProject(crashAdmin, "crash-q");
                createEntity(crashAdmin, projectQ, "CrashSeed");
                assertThat(holderInstance(projectQ)).isEqualTo(instanceId(owner));
                Exchange staged = stageUpload(crashAdmin, projectQ);
                assertThat(staged.status()).as(staged.body()).isBetween(200, 299);
                JsonNode preview = JSON.readTree(staged.body());
                String uploadId = preview.path("uploadId").asString();
                long baseRevision = preview.path("baseRevision").asLong();
                assertThat(uploadId).isNotBlank();

                double loadSeconds = loadMeanSeconds(owner);
                owner.context.getBean(LeaseKeeper.class).stopRenewals();
                ((WebServerApplicationContext) owner.context).getWebServer().stop();

                long budgetNanos = LEASE_TTL.toNanos()
                        + TimeUnit.MILLISECONDS.toNanos((long) (loadSeconds * 1000d))
                        + TimeUnit.SECONDS.toNanos(2);
                long startedAt = System.nanoTime();
                boolean taken = false;
                Exchange last = null;
                while (System.nanoTime() - startedAt <= budgetNanos + TimeUnit.SECONDS.toNanos(5)) {
                    last = createEntityOnce(adminB, projectQ, "CrashTakeover");
                    if (last.status() / 100 == 2
                            || confirmedUnknown(adminB, projectQ, "CrashTakeover", last, unknown502)) {
                        taken = true;
                        break;
                    }
                    long waitMs = 200;
                    if (last.retryAfterSeconds() > 0) {
                        waitMs = Math.min(1_000L, last.retryAfterSeconds() * 1000L);
                    }
                    Thread.sleep(waitMs);
                }
                long elapsed = System.nanoTime() - startedAt;
                assertThat(taken)
                        .as(
                                "takeover within budget loadS=%s last=%s",
                                loadSeconds, last == null ? "none" : last.status() + " " + last.body())
                        .isTrue();
                assertThat(elapsed).isLessThanOrEqualTo(budgetNanos);
                assertThat(holderInstance(projectQ)).isEqualTo(instanceId(b));
                JsonNode history = revisions(adminB, projectQ);
                assertConsecutiveRevisions(history, 1);
                assertThat(history.toString()).contains("CrashSeed");
                assertThat(history.toString()).containsOnlyOnce("Created class CrashTakeover");

                Exchange applied = adminB.post(
                        "/api/projects/" + projectQ + "/merge-uploads/" + uploadId + "/apply",
                        Map.of("baseRevision", baseRevision, "description", "after-transfer"));
                assertThat(applied.status()).as(applied.body()).isEqualTo(404);
                assertThat(JSON.readTree(applied.body()).path("code").asString())
                        .isEqualTo("UPLOAD_NOT_FOUND");
                log.info(
                        "crash-takeover elapsedMs={} loadS={} budgetMs={}",
                        TimeUnit.NANOSECONDS.toMillis(elapsed),
                        loadSeconds,
                        TimeUnit.NANOSECONDS.toMillis(budgetNanos));
                return null;
            });
        } finally {
            log.info("P10-12 timings: {}", timings);
            log.info("drain retries={} unknown502={}", drainRetries.get(), unknown502.get());
            closeQuietly(crashed);
            closeQuietly(b);
            closeQuietly(a);
        }
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    void single_instance_login_edit_and_events_still_work() throws Exception {
        Path data = Files.createTempDirectory("wp-p10-12-single-");
        Node node = start("single", data, false, "immediate");
        try {
            CookieJar jar = new CookieJar();
            Api api = new Api(node.port, jar);
            timed("9-single", () -> {
                api.login(ADMIN, ADMIN_PASSWORD);
                String projectId = createProject(api, "single-p");
                String iri = createEntity(api, projectId, "SingleClass");
                putComment(api, projectId, iri, "single-note");
                JsonNode children = JSON.readTree(
                        api.get("/api/projects/" + projectId + "/hierarchies/class/children", Map.of("parent", THING))
                                .requireOk()
                                .body());
                assertThat(displayNames(children)).contains("SingleClass");
                JsonNode hits = JSON.readTree(
                        api.get("/api/projects/" + projectId + "/search", Map.of("q", "SingleClass", "limit", "20"))
                                .requireOk()
                                .body());
                assertThat(iris(hits)).contains(iri);
                byte[] turtle = api.download("/api/projects/" + projectId + "/download", Map.of("format", "ttl"));
                assertThat(turtle).isNotEmpty();
                try (SseStream sse = sse(node.port, projectId, jar, null)) {
                    createEntity(api, projectId, "SingleFromSse");
                    SseFrame frame = sse.awaitContaining(Duration.ofSeconds(8), "SingleFromSse");
                    assertThat(frame.event()).isNotEqualTo("resync");
                }
                long after = head(api, projectId);
                HttpClient pollClient = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(5))
                        .build();
                var pollResult = new java.util.concurrent.CompletableFuture<HttpResponse<String>>();
                Thread poller = Thread.ofVirtual().name("wp-p10-12-single-poll").start(() -> {
                    try {
                        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                                        + node.port
                                        + "/api/projects/"
                                        + projectId
                                        + "/events/poll?after="
                                        + after
                                        + "&timeout=25"))
                                .timeout(Duration.ofSeconds(30))
                                .header(HttpHeaders.COOKIE, jar.header())
                                .GET()
                                .build();
                        pollResult.complete(pollClient.send(request, HttpResponse.BodyHandlers.ofString()));
                    } catch (Exception failure) {
                        pollResult.completeExceptionally(failure);
                    }
                });
                try {
                    Thread.sleep(400);
                    createEntity(api, projectId, "SinglePoll");
                    HttpResponse<String> poll = pollResult.get(8, TimeUnit.SECONDS);
                    assertThat(poll.statusCode()).isEqualTo(200);
                    assertThat(poll.body()).contains("SinglePoll");
                } finally {
                    poller.join(2_000);
                    pollClient.close();
                }
                Exchange unauthenticated = new Api(node.port, new CookieJar()).get("/api/projects/" + projectId);
                assertThat(unauthenticated.status()).isEqualTo(401);
                Integer leases = jdbc().queryForObject(
                                "select count(*) from project_leases where project_id = ?",
                                Integer.class,
                                UUID.fromString(projectId));
                assertThat(leases).isZero();
                return null;
            });
        } finally {
            log.info("P10-12 timings: {}", timings);
            closeQuietly(node);
        }
    }

    private <T> T timed(String name, Scenario<T> scenario) throws Exception {
        long started = System.nanoTime();
        T result = scenario.run();
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        timings.add(name + "=" + ms + "ms");
        log.info("scenario {} {} ms", name, ms);
        return result;
    }

    private static Node start(String name, Path dataDir, boolean cluster, String shutdown) {
        int port = freePort();
        List<String> args = new ArrayList<>();
        args.add("--server.port=" + port);
        args.add("--spring.datasource.url=" + postgres.getJdbcUrl());
        args.add("--spring.datasource.username=" + postgres.getUsername());
        args.add("--spring.datasource.password=" + postgres.getPassword());
        args.add("--wp.data-dir=" + dataDir.toAbsolutePath());
        args.add("--wp.bootstrap.admin.username=" + ADMIN);
        args.add("--wp.bootstrap.admin.password=" + ADMIN_PASSWORD);
        args.add("--wp.bootstrap.admin.email=admin@example.com");
        args.add("--server.shutdown=" + shutdown);
        args.add("--spring.main.banner-mode=off");
        if (cluster) {
            args.add("--wp.cluster.enabled=true");
            args.add("--wp.cluster.advertised-url=http://127.0.0.1:" + port);
            args.add("--wp.cluster.lease-ttl=6s");
            args.add("--wp.cluster.renew-interval=2s");
            args.add("--wp.cluster.fence-margin=1s");
            args.add("--wp.cluster.drain-delay=1s");
            args.add("--spring.lifecycle.timeout-per-shutdown-phase=30s");
        } else {
            args.add("--wp.cluster.enabled=false");
        }
        ConfigurableApplicationContext context =
                new SpringApplicationBuilder(WpApplication.class).run(args.toArray(String[]::new));
        return new Node(name, port, context);
    }

    @SuppressWarnings("rawtypes")
    private static void assertRoutingBeforeSessionAndSecurity(ConfigurableApplicationContext context) {
        int project = context.getBean("projectRoutingFilter", FilterRegistrationBean.class)
                .getOrder();
        int mcp = context.getBean("mcpRoutingFilter", FilterRegistrationBean.class)
                .getOrder();
        assertThat(project).isEqualTo(ClusterFilterOrder.ROUTING);
        assertThat(mcp).isEqualTo(ClusterFilterOrder.MCP_ROUTING);
        assertThat(context.getBeanNamesForType(SessionRepositoryFilter.class))
                .as("SessionRepositoryFilter bean")
                .isNotEmpty();
        assertThat(context.getBean("springSecurityFilterChain", Filter.class)).isNotNull();
        int security = -100;
        assertThat(project).isLessThan(SessionRepositoryFilter.DEFAULT_ORDER).isLessThan(security);
        assertThat(mcp).isLessThan(SessionRepositoryFilter.DEFAULT_ORDER).isLessThan(security);
    }

    private static void assertSameProjectViews(Api owner, Api other, String projectId, String expectedName) {
        JsonNode childrenOwner = JSON.readTree(
                owner.get("/api/projects/" + projectId + "/hierarchies/class/children", Map.of("parent", THING))
                        .requireOk()
                        .body());
        JsonNode childrenOther = JSON.readTree(
                other.get("/api/projects/" + projectId + "/hierarchies/class/children", Map.of("parent", THING))
                        .requireOk()
                        .body());
        assertThat(displayNames(childrenOther)).isEqualTo(displayNames(childrenOwner));
        assertThat(displayNames(childrenOther)).contains(expectedName);

        JsonNode searchOwner = JSON.readTree(
                owner.get("/api/projects/" + projectId + "/search", Map.of("q", expectedName, "limit", "20"))
                        .requireOk()
                        .body());
        JsonNode searchOther = JSON.readTree(
                other.get("/api/projects/" + projectId + "/search", Map.of("q", expectedName, "limit", "20"))
                        .requireOk()
                        .body());
        assertThat(iris(searchOther)).isEqualTo(iris(searchOwner));
        assertThat(iris(searchOther)).isNotEmpty();

        String iri = iris(searchOwner).getFirst();
        JsonNode frameOwner =
                JSON.readTree(owner.get("/api/projects/" + projectId + "/frames/class", Map.of("iri", iri))
                        .requireOk()
                        .body());
        JsonNode frameOther =
                JSON.readTree(other.get("/api/projects/" + projectId + "/frames/class", Map.of("iri", iri))
                        .requireOk()
                        .body());
        assertThat(frameOther).isEqualTo(frameOwner);

        byte[] downloadOwner = owner.download("/api/projects/" + projectId + "/download", Map.of("format", "ttl"));
        byte[] downloadOther = other.download("/api/projects/" + projectId + "/download", Map.of("format", "ttl"));
        assertThat(downloadOther).isEqualTo(downloadOwner);
        assertThat(downloadOther).isNotEmpty();
    }

    private static String createProject(Api api, String name) {
        Exchange exchange = api.post("/api/projects", Map.of("name", name, "description", "p10-12"));
        assertThat(exchange.status()).as(exchange.body()).isEqualTo(201);
        return JSON.readTree(exchange.body()).path("projectId").asString();
    }

    private static String createEntity(Api api, String projectId, String name) {
        Exchange exchange = createEntityOnce(api, projectId, name);
        assertThat(exchange.status()).as(exchange.body()).isBetween(200, 299);
        return JSON.readTree(exchange.body())
                .path("entities")
                .get(0)
                .path("iri")
                .asString();
    }

    private static Exchange createEntityOnce(Api api, String projectId, String name) {
        return api.post(
                "/api/projects/" + projectId + "/entities",
                Map.of("entityType", "CLASS", "names", List.of(name), "parents", List.of(THING)));
    }

    private static void createEntityWithRetry(
            Api api, String projectId, String name, AtomicInteger retries, AtomicInteger unknown502) throws Exception {
        Exchange current = createEntityOnce(api, projectId, name);
        int remaining = 3;
        while (true) {
            if (current.status() / 100 == 2) {
                return;
            }
            if (confirmedUnknown(api, projectId, name, current, unknown502)) {
                return;
            }
            if (remaining <= 0 || (!retryable503(current) && current.status() != 502)) {
                assertThat(current.status()).as(current.body()).isBetween(200, 299);
                return;
            }
            remaining--;
            retries.incrementAndGet();
            long waitSeconds = Math.max(1, current.retryAfterSeconds());
            Thread.sleep(TimeUnit.SECONDS.toMillis(waitSeconds));
            current = createEntityOnce(api, projectId, name);
        }
    }

    private static boolean confirmedUnknown(
            Api api, String projectId, String name, Exchange exchange, AtomicInteger unknown502) {
        if (exchange.status() != 502 || !"PROJECT_OWNER_RESULT_UNKNOWN".equals(exchange.code())) {
            return false;
        }
        unknown502.incrementAndGet();
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (true) {
            Boolean found = hasEntity(api, projectId, name);
            if (found != null) {
                return found;
            }
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("502 PROJECT_OWNER_RESULT_UNKNOWN still unconfirmed for " + name);
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted confirming 502 for " + name, interrupted);
            }
        }
    }

    private static boolean retryable503(Exchange exchange) {
        if (exchange.status() != 503) {
            return false;
        }
        String code = exchange.code();
        return "PROJECT_OWNED_ELSEWHERE".equals(code)
                || "PROJECT_MOVING".equals(code)
                || "PROJECT_OWNER_UNAVAILABLE".equals(code);
    }

    private static Boolean hasEntity(Api api, String projectId, String name) {
        Exchange children =
                api.get("/api/projects/" + projectId + "/hierarchies/class/children", Map.of("parent", THING));
        if (children.status() / 100 != 2) {
            return null;
        }
        return displayNames(JSON.readTree(children.body())).contains(name);
    }

    private static void putComment(Api api, String projectId, String iri, String note) {
        JsonNode from = JSON.readTree(api.get("/api/projects/" + projectId + "/frames/class", Map.of("iri", iri))
                .requireOk()
                .body());
        ObjectNode to = (ObjectNode) JSON.readTree(JSON.writeValueAsString(from));
        ((ArrayNode) to.get("annotations")).add(commentNode(note));
        Exchange updated = api.put("/api/projects/" + projectId + "/frames/class", Map.of("from", from, "to", to));
        assertThat(updated.status()).as(updated.body()).isEqualTo(200);
    }

    private static ObjectNode commentNode(String note) {
        ObjectNode property = JSON.createObjectNode();
        property.put("iri", COMMENT);
        property.put("entityType", "ANNOTATION_PROPERTY");
        property.put("displayName", "rdfs:comment");
        property.put("hasChildren", false);
        property.put("deprecated", false);
        ObjectNode value = JSON.createObjectNode();
        value.put("type", "literal");
        value.put("lexical", note);
        value.put("datatype", XSD_STRING);
        ObjectNode annotation = JSON.createObjectNode();
        annotation.set("property", property);
        annotation.set("value", value);
        return annotation;
    }

    private static String issueApiKey(Api api) {
        Exchange exchange = api.post("/api/me/api-keys", Map.of("name", "p10-12"));
        assertThat(exchange.status()).as(exchange.body()).isEqualTo(201);
        String key = JSON.readTree(exchange.body()).path("apiKey").asString();
        assertThat(key).isNotBlank();
        return key;
    }

    private static JsonNode searchEntities(int port, String apiKey, String projectId, String query) throws Exception {
        String payload =
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"search_entities\","
                        + "\"arguments\":{\"projectId\":\""
                        + projectId
                        + "\",\"query\":\""
                        + query
                        + "\",\"limit\":20}}}";
        return mcpCall(port, apiKey, payload).path("result");
    }

    private static JsonNode proposeCreate(int port, String apiKey, String projectId, String name) throws Exception {
        String payload =
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"propose_create_entities\","
                        + "\"arguments\":{\"projectId\":\""
                        + projectId
                        + "\",\"entityType\":\"CLASS\",\"names\":[\""
                        + name
                        + "\"],\"parents\":[\""
                        + THING
                        + "\"]}}}";
        JsonNode rpc = mcpCall(port, apiKey, payload);
        assertThat(rpc.path("result").path("proposalId").isMissingNode()).isFalse();
        return rpc;
    }

    private static JsonNode mcpCall(int port, String apiKey, String payload) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                .timeout(Duration.ofSeconds(30))
                .header(HttpHeaders.ACCEPT, "application/json, text/event-stream")
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(ApiKeyAuthenticationFilter.HEADER, apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        JsonNode rpc = jsonRpc(response.body());
        assertThat(rpc.path("result").path("isError").asBoolean()).isFalse();
        String text = rpc.path("result").path("content").path(0).path("text").asString();
        assertThat(text).isNotBlank();
        return JSON.readTree(text);
    }

    private static JsonNode jsonRpc(String body) {
        String json = body;
        int data = body.indexOf("data:");
        if (data >= 0) {
            int end = body.indexOf('\n', data);
            json = (end < 0 ? body.substring(data + 5) : body.substring(data + 5, end)).strip();
        }
        return JSON.readTree(json);
    }

    private static Exchange stageUpload(Api api, String projectId) throws IOException {
        Path file = TestOntologies.dir().resolve("warehouse-sample.ttl");
        assertThat(file).isRegularFile();
        MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
        parts.add("file", new FileSystemResource(file.toAbsolutePath()));
        parts.add("mode", "NEW_VERSION");
        return api.postMultipart("/api/projects/" + projectId + "/merge-uploads", parts);
    }

    private static JsonNode revisions(Api api, String projectId) {
        return JSON.readTree(api.get("/api/projects/" + projectId + "/revisions", Map.of("page", "0", "size", "100"))
                .requireOk()
                .body());
    }

    private static long head(Api api, String projectId) {
        JsonNode page = revisions(api, projectId);
        if (page.path("total").asLong() == 0 || page.path("revisions").isEmpty()) {
            return 0;
        }
        return page.path("revisions").get(0).path("revNo").asLong();
    }

    private static void assertConsecutiveRevisions(JsonNode history, long minHead) {
        List<Long> numbers = new ArrayList<>();
        history.path("revisions").forEach(node -> numbers.add(node.path("revNo").asLong()));
        assertThat(numbers).isNotEmpty();
        long newest = numbers.getFirst();
        assertThat(newest).isGreaterThanOrEqualTo(minHead);
        for (int i = 0; i < numbers.size(); i++) {
            assertThat(numbers.get(i)).isEqualTo(newest - i);
        }
        assertThat(numbers.getLast()).isEqualTo(1L);
    }

    private static SseStream sse(int port, String projectId, CookieJar cookies, String lastEventId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/projects/" + projectId + "/events"))
                .timeout(Duration.ofMinutes(2))
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .GET();
        if (!cookies.isEmpty()) {
            builder.header(HttpHeaders.COOKIE, cookies.header());
        }
        if (lastEventId != null) {
            builder.header("Last-Event-ID", lastEventId);
        }
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        HttpResponse<InputStream> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            String body = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
            response.body().close();
            client.close();
            throw new AssertionError("sse status " + response.statusCode() + " " + body);
        }
        return new SseStream(client, response.body());
    }

    private static double loaded(Node node) {
        Gauge gauge = node.context
                .getBean(MeterRegistry.class)
                .get("wp.runtime.loaded")
                .gauge();
        assertThat(gauge).isNotNull();
        return gauge.value();
    }

    private static double loadMeanSeconds(Node node) {
        Timer timer = node.context
                .getBean(MeterRegistry.class)
                .find("wp.runtime.load")
                .timer();
        if (timer == null || timer.count() == 0) {
            return 0d;
        }
        return timer.totalTime(TimeUnit.SECONDS) / timer.count();
    }

    private static String instanceId(Node node) {
        return node.context.getBean(ClusterInstanceId.class).value();
    }

    private static JdbcTemplate jdbc() {
        return new JdbcTemplate(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    private static String holderInstance(String projectId) {
        return jdbc().queryForObject(
                        "select instance_id from project_leases where project_id = ?",
                        String.class,
                        UUID.fromString(projectId));
    }

    private static LeaseSnapshot lease(String projectId) {
        return jdbc().queryForObject(
                        "select instance_id, epoch, expires_at from project_leases where project_id = ?",
                        (rs, row) -> new LeaseSnapshot(
                                rs.getString("instance_id"),
                                rs.getLong("epoch"),
                                rs.getTimestamp("expires_at").toInstant()),
                        UUID.fromString(projectId));
    }

    private static List<String> displayNames(JsonNode nodes) {
        List<String> values = new ArrayList<>();
        JsonNode array = nodes.isArray() ? nodes : nodes.path("results");
        if (!array.isArray()) {
            array = nodes.path("hits");
        }
        if (array.isArray()) {
            array.forEach(node -> values.add(node.path("displayName").asString()));
        }
        return values;
    }

    private static List<String> iris(JsonNode nodes) {
        List<String> values = new ArrayList<>();
        JsonNode array = nodes.isArray() ? nodes : nodes.path("results");
        if (!array.isArray()) {
            array = nodes.path("hits");
        }
        if (array.isArray()) {
            array.forEach(node -> values.add(node.path("iri").asString()));
        }
        return values;
    }

    private static List<String> lexicals(JsonNode annotations) {
        List<String> values = new ArrayList<>();
        annotations.forEach(
                node -> values.add(node.path("value").path("lexical").asString()));
        return values;
    }

    private static void awaitHolder(Api api, String projectId, String expectedInstance, Duration timeout)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            api.get("/api/projects/" + projectId);
            if (expectedInstance.equals(holderInstance(projectId))) {
                return;
            }
            Thread.sleep(200);
        }
        assertThat(holderInstance(projectId)).isEqualTo(expectedInstance);
    }

    private static void waitUntil(BooleanSupplier condition, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("condition not met within " + timeout);
            }
            Thread.sleep(50);
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException("no free port", ex);
        }
    }

    private static void closeQuietly(Node node) {
        if (node == null || node.context == null) {
            return;
        }
        try {
            node.context.close();
        } catch (RuntimeException ignored) {
            // already closing
        }
    }

    private record Node(String name, int port, ConfigurableApplicationContext context) {}

    private record LeaseSnapshot(String instanceId, long epoch, Instant expiresAt) {}

    private record SseFrame(String id, String event, String data) {}

    @FunctionalInterface
    private interface Scenario<T> {
        T run() throws Exception;
    }

    private static final class CookieJar {
        private final Map<String, String> cookies = new LinkedHashMap<>();

        synchronized String get(String name) {
            return cookies.get(name);
        }

        synchronized boolean isEmpty() {
            return cookies.isEmpty();
        }

        synchronized String header() {
            return cookies.entrySet().stream()
                    .map(entry -> entry.getKey() + "=" + entry.getValue())
                    .reduce((left, right) -> left + "; " + right)
                    .orElse("");
        }

        synchronized void store(List<String> setCookie) {
            if (setCookie == null) {
                return;
            }
            for (String header : setCookie) {
                String pair = header.split(";", 2)[0];
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    String name = pair.substring(0, eq).strip();
                    String value = pair.substring(eq + 1).strip();
                    if (value.isEmpty() || header.toLowerCase().contains("max-age=0")) {
                        cookies.remove(name);
                    } else {
                        cookies.put(name, value);
                    }
                }
            }
        }
    }

    private static final class Api implements AutoCloseable {
        private final CookieJar cookies;
        private final HttpClient http;
        private final RestClient rest;

        private Api(int port, CookieJar cookies) {
            this.cookies = cookies;
            this.http = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
            factory.enableCompression(false);
            factory.setReadTimeout(Duration.ofSeconds(40));
            this.rest = RestClient.builder()
                    .baseUrl("http://127.0.0.1:" + port)
                    .requestFactory(factory)
                    .requestInterceptor((request, body, execution) -> {
                        if (!cookies.isEmpty()) {
                            request.getHeaders().set(HttpHeaders.COOKIE, cookies.header());
                        }
                        String csrf = cookies.get("XSRF-TOKEN");
                        if (csrf != null
                                && request.getMethod() != HttpMethod.GET
                                && request.getMethod() != HttpMethod.HEAD) {
                            request.getHeaders().set(CSRF_HEADER, csrf);
                        }
                        ClientHttpResponse response = execution.execute(request, body);
                        cookies.store(response.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE));
                        return response;
                    })
                    .build();
        }

        private void login(String username, String password) {
            get("/api/auth/me");
            Exchange logged = post("/api/auth/login", Map.of("username", username, "password", password));
            assertThat(logged.status()).as(logged.body()).isEqualTo(200);
            assertThat(cookies.get("JSESSIONID")).isNotBlank();
            assertThat(cookies.get("XSRF-TOKEN")).isNotBlank();
        }

        private Exchange get(String path) {
            return get(path, Map.of());
        }

        private Exchange get(String path, Map<String, String> query) {
            return rest.get()
                    .uri(builder -> {
                        builder.path(path);
                        query.forEach(builder::queryParam);
                        return builder.build();
                    })
                    .exchange((request, response) -> read(response));
        }

        private Exchange post(String path, Object body) {
            return send(HttpMethod.POST, path, body);
        }

        private Exchange put(String path, Object body) {
            return send(HttpMethod.PUT, path, body);
        }

        private Exchange delete(String path) {
            return rest.method(HttpMethod.DELETE).uri(path).exchange((request, response) -> read(response));
        }

        private Exchange postMultipart(String path, MultiValueMap<String, Object> parts) {
            return rest.post()
                    .uri(path)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(parts)
                    .exchange((request, response) -> read(response));
        }

        private byte[] download(String path, Map<String, String> query) {
            return rest.get()
                    .uri(builder -> {
                        builder.path(path);
                        query.forEach(builder::queryParam);
                        return builder.build();
                    })
                    .exchange((request, response) -> {
                        assertThat(response.getStatusCode().value()).isBetween(200, 299);
                        return response.getBody().readAllBytes();
                    });
        }

        private Exchange send(HttpMethod method, String path, Object body) {
            return rest.method(method)
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(JSON.writeValueAsString(body))
                    .exchange((request, response) -> read(response));
        }

        private Exchange read(ClientHttpResponse response) throws IOException {
            byte[] bytes = response.getBody().readAllBytes();
            HttpHeaders headers = new HttpHeaders();
            headers.putAll(response.getHeaders());
            return new Exchange(response.getStatusCode().value(), new String(bytes, StandardCharsets.UTF_8), headers);
        }

        @Override
        public void close() {
            http.close();
        }
    }

    private record Exchange(int status, String body, HttpHeaders headers) {
        Exchange requireOk() {
            assertThat(status).as(body).isBetween(200, 299);
            return this;
        }

        String code() {
            if (body == null || body.isBlank()) {
                return "";
            }
            return JSON.readTree(body).path("code").asString();
        }

        long retryAfterSeconds() {
            String header = headers.getFirst(HttpHeaders.RETRY_AFTER);
            if (header == null || header.isBlank()) {
                return -1;
            }
            try {
                return Long.parseLong(header.strip());
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
    }

    private static final class SseStream implements AutoCloseable {
        private final HttpClient client;
        private final InputStream input;
        private final BlockingQueue<SseFrame> frames = new LinkedBlockingQueue<>();
        private final Thread reader;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean eof = new AtomicBoolean();

        private SseStream(HttpClient client, InputStream input) {
            this.client = client;
            this.input = input;
            this.reader = Thread.ofVirtual().start(this::read);
        }

        private SseFrame awaitNamed(Duration timeout) throws InterruptedException {
            return awaitContaining(timeout, null);
        }

        private SseFrame awaitContaining(Duration timeout, String text) throws InterruptedException {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (true) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    throw new AssertionError("no matching SSE frame");
                }
                SseFrame frame = frames.poll(left, TimeUnit.NANOSECONDS);
                assertThat(frame).isNotNull();
                if (frame.event() == null) {
                    continue;
                }
                if (text == null || frame.data().contains(text)) {
                    return frame;
                }
            }
        }

        private void awaitClose(Duration timeout) throws InterruptedException {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!eof.get() && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            assertThat(eof.get()).isTrue();
        }

        private void read() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                String id = null;
                String event = null;
                StringBuilder data = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (event != null || !data.isEmpty()) {
                            frames.add(new SseFrame(id, event, data.toString()));
                        }
                        id = null;
                        event = null;
                        data.setLength(0);
                        continue;
                    }
                    if (line.startsWith(":")) {
                        continue;
                    }
                    int colon = line.indexOf(':');
                    if (colon < 0) {
                        continue;
                    }
                    String field = line.substring(0, colon);
                    String value = line.substring(colon + 1);
                    if (value.startsWith(" ")) {
                        value = value.substring(1);
                    }
                    switch (field) {
                        case "id" -> id = value;
                        case "event" -> event = value;
                        case "data" -> {
                            if (!data.isEmpty()) {
                                data.append('\n');
                            }
                            data.append(value);
                        }
                        default -> {
                            // ignore retry / unknown
                        }
                    }
                }
            } catch (IOException ex) {
                // closed by the test or the owner
            } finally {
                eof.set(true);
            }
        }

        @Override
        public void close() throws InterruptedException {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                input.close();
            } catch (IOException ex) {
                // closing unblocks the reader
            }
            client.close();
            reader.join(2_000);
        }
    }
}
