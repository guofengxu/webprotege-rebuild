package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Wrapper;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.semanticweb.owlapi.formats.TurtleDocumentFormat;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLOntology;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.WpApplication;
import wprebuild.app.ontology.ProjectHandle;
import wprebuild.app.ontology.ProjectRuntimeFactory;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.app.revision.AppendFence;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.ontology.ProjectOntologies;
import wprebuild.kernel.testsupport.SyntheticOntologyGenerator;
import wprebuild.kernel.testsupport.TestOntologies;

/**
 * Two {@link WpApplication} processes on one Testcontainers database (P10-01).
 *
 * <p>Gate facts: Surefire {@code -Dtest=MultiInstancePoc -Dbench=true} (card acceptance); Glob found
 * no existing MultiInstancePoc; reports are markdown under {@code docs/perf} (full) or {@code
 * target/} (smoke) with synthetic values only; user asked {@code 完成 P10-01-cluster-lease-poc}.
 */
@Testcontainers
@EnabledIfSystemProperty(named = "bench", matches = "true")
class MultiInstancePoc {

    private static final Logger log = LoggerFactory.getLogger(MultiInstancePoc.class);

    private static final String ADMIN = "admin";
    private static final String ADMIN_PASSWORD = "admin-password";
    private static final String THING = "http://www.w3.org/2002/07/owl#Thing";
    private static final Duration LEASE_TTL = Duration.ofSeconds(6);
    private static final Duration FENCE_MARGIN = Duration.ofSeconds(1);
    private static final int SYNTHETIC_CLASSES = 16_667;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @Test
    @Timeout(value = 30, unit = TimeUnit.MINUTES)
    void measures_the_cluster_lease_poc() throws Exception {
        boolean smoke = Boolean.getBoolean("bench.smoke");
        Path dataA = Files.createTempDirectory("wp-poc-a-");
        Path dataB = Files.createTempDirectory("wp-poc-b-");
        Node a = start("a", dataA);
        Node b = start("b", dataB);
        try {
            String token = token(a);
            Client client = new Client(a, b, token);
            Report report = new Report(smoke);
            measureOverhead(a, b, client, report);
            DualWrite dual = measureDualWrite(a, b, client, smoke);
            report.dual = dual;
            Isolation isolation = measureIsolation(a, b, client, smoke);
            report.isolation = isolation;
            report.throughput = measureThroughput(a, b, client, smoke);
            report.takeovers = measureTakeover(a, b, client, smoke);
            Path written = writeReport(report);
            assertThat(written).isRegularFile();
            if (!smoke) {
                assertThat(dual.contiguous).isTrue();
                assertThat(dual.missingEntities).isZero();
                assertThat(dual.axiomsMatch).isTrue();
                assertThat(dual.unexpectedErrors).isEmpty();
                assertThat(dual.finalFailuresWithRetry).isZero();
                assertThat(isolation.aStoppedBeforeDbExpiry).isTrue();
                assertThat(isolation.fenced).isTrue();
                assertThat(report.overhead.getNoSql).isTrue();
                assertThat(report.overhead.fenceStatements).isEqualTo(1);
                assertThat(report.overhead.renewOne).isEqualTo(2);
                assertThat(report.overhead.renewTwenty).isEqualTo(2);
                for (Takeover takeover : report.takeovers) {
                    assertThat(takeover.withinBudget).isTrue();
                }
            }
        } finally {
            closeQuietly(b);
            closeQuietly(a);
        }
    }

    private static void measureOverhead(Node a, Node b, Client client, Report report) {
        String projectId = createProject(client.preferred(a), "overhead");
        client.createEntity(a, projectId, "OverheadSeed", false);
        a.keeper.stopRenewals();
        b.keeper.stopRenewals();
        ProjectId id = new ProjectId(UUID.fromString(projectId));
        String thread = Thread.currentThread().getName();
        int beforeGet = a.probe.countOn(thread);
        a.registry.get(id);
        int getSql = a.probe.countOn(thread) - beforeGet;
        int beforeFence = a.probe.countMatching("for share");
        client.createEntity(a, projectId, "OverheadFence", false);
        int fenceSql = a.probe.countMatching("for share") - beforeFence;
        int renewOne = countRenewCycle(a);
        for (int i = 0; i < 19; i++) {
            String extra = createProject(client.preferred(a), "held-" + i);
            a.registry.get(new ProjectId(UUID.fromString(extra)));
        }
        int renewTwenty = countRenewCycle(a);
        a.keeper.start();
        b.keeper.start();
        report.overhead = new Overhead(getSql == 0, fenceSql, renewOne, renewTwenty);
        log.info("overhead getSql={} fenceSql={} renew1={} renew20={}", getSql, fenceSql, renewOne, renewTwenty);
    }

    private static int countRenewCycle(Node node) {
        String thread = Thread.currentThread().getName();
        int before = node.probe.countOn(thread);
        node.keeper.renewCycle();
        return node.probe.countOn(thread) - before;
    }

    private static DualWrite measureDualWrite(Node a, Node b, Client client, boolean smoke) throws Exception {
        String projectId = createProject(client.preferred(a), "dual-write");
        client.createEntity(a, projectId, "DualSeed", true);
        int threads = smoke ? 1 : 4;
        long durationMs = smoke ? 3_000L : 60_000L;
        long evictEveryMs = smoke ? 1_500L : 5_000L;
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicLong names = new AtomicLong();
        ConcurrentLinkedQueue<Created> created = new ConcurrentLinkedQueue<>();
        LongAdder firstOk = new LongAdder();
        LongAdder first503 = new LongAdder();
        LongAdder first409 = new LongAdder();
        LongAdder firstOther = new LongAdder();
        LongAdder retriedFailures = new LongAdder();
        Set<String> unexpectedSync = new HashSet<>();
        AtomicInteger unexpectedLock = new AtomicInteger();
        Thread evictor = Thread.ofVirtual().name("wp-poc-evict").start(() -> {
            while (running.get()) {
                try {
                    Thread.sleep(evictEveryMs);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                ProjectId id = new ProjectId(UUID.fromString(projectId));
                if (a.ownership.heldEpoch(id).isPresent()) {
                    a.registry.evict(id);
                } else if (b.ownership.heldEpoch(id).isPresent()) {
                    b.registry.evict(id);
                }
            }
        });
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch ready = new CountDownLatch(threads * 2);
            CountDownLatch start = new CountDownLatch(1);
            for (int i = 0; i < threads; i++) {
                pool.submit(writer(
                        a,
                        client,
                        projectId,
                        names,
                        running,
                        created,
                        firstOk,
                        first503,
                        first409,
                        firstOther,
                        retriedFailures,
                        unexpectedSync,
                        unexpectedLock,
                        ready,
                        start));
                pool.submit(writer(
                        b,
                        client,
                        projectId,
                        names,
                        running,
                        created,
                        firstOk,
                        first503,
                        first409,
                        firstOther,
                        retriedFailures,
                        unexpectedSync,
                        unexpectedLock,
                        ready,
                        start));
            }
            assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            Thread.sleep(durationMs);
            running.set(false);
            pool.shutdown();
            assertThat(pool.awaitTermination(2, TimeUnit.MINUTES)).isTrue();
        } finally {
            running.set(false);
            evictor.interrupt();
        }
        Thread.sleep(500);
        JdbcTemplate template = jdbc();
        List<Long> revNos = template.query(
                "select rev_no from revisions where project_id = ? order by rev_no",
                (rs, row) -> rs.getLong(1),
                UUID.fromString(projectId));
        boolean contiguous = !revNos.isEmpty() && revNos.getFirst() == 1L;
        for (int i = 0; i < revNos.size(); i++) {
            if (revNos.get(i) != i + 1L) {
                contiguous = false;
                break;
            }
        }
        int missing = 0;
        for (Created item : created) {
            Integer count = template.queryForObject(
                    "select count(*) from revision_subjects where project_id = ? and subject_iri = ?",
                    Integer.class,
                    UUID.fromString(projectId),
                    item.iri());
            if (count == null || count != 1) {
                missing++;
            }
        }
        boolean axiomsMatch = axiomsMatch(holder(a, b, new ProjectId(UUID.fromString(projectId))), projectId);
        long totalFirst = firstOk.sum() + first503.sum() + first409.sum() + firstOther.sum();
        double errorShare = totalFirst == 0 ? 0d : (first503.sum() + first409.sum()) / (double) totalFirst;
        log.info(
                "dual-write ok={} 503={} 409={} other={} retryFail={} missing={} contiguous={} axioms={}",
                firstOk.sum(),
                first503.sum(),
                first409.sum(),
                firstOther.sum(),
                retriedFailures.sum(),
                missing,
                contiguous,
                axiomsMatch);
        return new DualWrite(
                firstOk.sum(),
                first503.sum(),
                first409.sum(),
                firstOther.sum(),
                errorShare,
                retriedFailures.sum(),
                missing,
                contiguous,
                axiomsMatch,
                List.copyOf(unexpectedSync),
                revNos.size());
    }

    private static Runnable writer(
            Node home,
            Client client,
            String projectId,
            AtomicLong names,
            AtomicBoolean running,
            ConcurrentLinkedQueue<Created> created,
            LongAdder firstOk,
            LongAdder first503,
            LongAdder first409,
            LongAdder firstOther,
            LongAdder retriedFailures,
            Set<String> unexpected,
            AtomicInteger unexpectedLock,
            CountDownLatch ready,
            CountDownLatch start) {
        return () -> {
            ready.countDown();
            try {
                start.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            while (running.get()) {
                String name = "C" + names.incrementAndGet();
                Exchange first = client.createEntityOnce(home, projectId, name);
                recordFirst(first, firstOk, first503, first409, firstOther, unexpected, unexpectedLock);
                Exchange resolved = first;
                if (first.status() == 503) {
                    resolved = client.retry503(home.other(client), projectId, name, first, 3);
                }
                if (resolved.status() / 100 == 2) {
                    created.add(new Created(resolved.iri(), resolved.revision()));
                } else if (first.status() == 503) {
                    retriedFailures.increment();
                }
            }
        };
    }

    private static void recordFirst(
            Exchange first,
            LongAdder firstOk,
            LongAdder first503,
            LongAdder first409,
            LongAdder firstOther,
            Set<String> unexpected,
            AtomicInteger unexpectedLock) {
        if (first.status() / 100 == 2) {
            firstOk.increment();
            return;
        }
        if (first.status() == 503
                && (ProblemDetailsAdviceCodes.OWNED.equals(first.code())
                        || ProblemDetailsAdviceCodes.MOVING.equals(first.code()))) {
            first503.increment();
            return;
        }
        if (first.status() == 409 && ProblemDetailsAdviceCodes.CONFLICT.equals(first.code())) {
            first409.increment();
            return;
        }
        firstOther.increment();
        synchronized (unexpectedLock) {
            unexpected.add(first.status() + " " + first.code());
        }
    }

    private static Isolation measureIsolation(Node a, Node b, Client client, boolean smoke) throws Exception {
        String projectId = createProject(client.preferred(a), "isolation");
        client.createEntity(a, projectId, "IsoSeed", true);
        a.keeper.failRenewals(true);
        long deadline = System.nanoTime() + LEASE_TTL.minus(FENCE_MARGIN).toNanos() + TimeUnit.SECONDS.toNanos(2);
        Exchange stopped = null;
        while (System.nanoTime() < deadline) {
            Exchange attempt = client.createEntityOnce(a, projectId, "IsoPoll" + System.nanoTime());
            if (attempt.status() == 503) {
                stopped = attempt;
                break;
            }
            Thread.sleep(smoke ? 50 : 25);
        }
        boolean stillHeldInDb = Boolean.TRUE.equals(jdbc().queryForObject(
                        "select expires_at > now() from project_leases where project_id = ?",
                        Boolean.class,
                        UUID.fromString(projectId)));
        boolean aStoppedBeforeDbExpiry = stopped != null && stillHeldInDb;
        a.keeper.failRenewals(false);
        String fenceProject = createProject(client.preferred(a), "fence-pause");
        client.createEntity(a, fenceProject, "FenceSeed", true);
        CountDownLatch pause = new CountDownLatch(1);
        a.fence.pauseBeforeCheck(pause);
        AtomicInteger pausedStatus = new AtomicInteger(-1);
        Thread paused = Thread.ofVirtual().name("wp-poc-paused-write").start(() -> {
            Exchange exchange = client.createEntityOnce(a, fenceProject, "PausedWrite");
            pausedStatus.set(exchange.status());
        });
        Thread.sleep(smoke ? 400 : 800);
        jdbc().update(
                        "update project_leases set expires_at = now() - interval '1 second' where project_id = ?",
                        UUID.fromString(fenceProject));
        client.createEntity(b, fenceProject, "BAfterPreempt", true);
        pause.countDown();
        paused.join(TimeUnit.SECONDS.toMillis(30));
        a.fence.pauseBeforeCheck(null);
        boolean fenced = pausedStatus.get() == 503;
        log.info(
                "isolation stopped503={} beforeDbExpiry={} fencedStatus={}",
                stopped != null,
                aStoppedBeforeDbExpiry,
                pausedStatus.get());
        return new Isolation(aStoppedBeforeDbExpiry, fenced, stopped == null ? "" : stopped.code());
    }

    private static Throughput measureThroughput(Node a, Node b, Client client, boolean smoke) throws Exception {
        long durationMs = smoke ? 1_000L : 10_000L;
        String single = createProject(client.preferred(a), "tput-single");
        long singleRate = editsPerSecond(client, a, single, durationMs);
        String left = createProject(client.preferred(a), "tput-a");
        String right = createProject(client.preferred(b), "tput-b");
        AtomicLong pair = new AtomicLong();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch done = new CountDownLatch(2);
            pool.submit(() -> {
                pair.addAndGet(editsPerSecond(client, a, left, durationMs));
                done.countDown();
            });
            pool.submit(() -> {
                pair.addAndGet(editsPerSecond(client, b, right, durationMs));
                done.countDown();
            });
            assertThat(done.await(durationMs + 30_000L, TimeUnit.MILLISECONDS)).isTrue();
        }
        log.info("throughput single={} pair={}", singleRate, pair.get());
        return new Throughput(singleRate, pair.get());
    }

    private static long editsPerSecond(Client client, Node node, String projectId, long durationMs) {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMs);
        long ok = 0;
        long seq = 0;
        while (System.nanoTime() < end) {
            Exchange exchange = client.createEntityOnce(node, projectId, "T" + (++seq));
            if (exchange.status() / 100 == 2) {
                ok++;
            }
        }
        return Math.round(ok * 1000d / durationMs);
    }

    private static List<Takeover> measureTakeover(Node a, Node b, Client client, boolean smoke) throws Exception {
        List<Takeover> results = new ArrayList<>();
        results.add(takeover(a, b, client, "warehouse", warehouseFile()));
        if (!smoke) {
            Path synthetic = Files.createTempFile("synthetic-50k-", ".ttl");
            OWLOntology ontology = SyntheticOntologyGenerator.generate(
                    new SyntheticOntologyGenerator.Parameters(SYNTHETIC_CLASSES, 4, 1, 0, 0, 20L));
            try (var out = Files.newOutputStream(synthetic)) {
                ontology.getOWLOntologyManager().saveOntology(ontology, new TurtleDocumentFormat(), out);
            }
            Node owner = a.context.isActive() ? a : b;
            Node standby = owner == a ? b : a;
            results.add(takeover(owner, standby, client, "synthetic-50k", synthetic));
        }
        return List.copyOf(results);
    }

    private static Takeover takeover(Node owner, Node standby, Client client, String label, Path file)
            throws Exception {
        String projectId = upload(client.preferred(owner), label, file);
        client.createEntity(owner, projectId, label + "Seed", true);
        ProjectId id = new ProjectId(UUID.fromString(projectId));
        owner.registry.evict(id);
        long loadStarted = System.nanoTime();
        owner.registry.get(id);
        double loadSeconds = (System.nanoTime() - loadStarted) / 1_000_000_000d;
        owner.keeper.stopRenewals();
        ((WebServerApplicationContext) owner.context).getWebServer().stop();
        long started = System.nanoTime();
        Exchange first = null;
        long budgetNanos = LEASE_TTL.toNanos()
                + TimeUnit.MILLISECONDS.toNanos((long) (loadSeconds * 1000d))
                + TimeUnit.SECONDS.toNanos(2);
        long giveUp = started + budgetNanos + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < giveUp) {
            Exchange attempt = client.createEntityOnce(standby, projectId, label + "Takeover");
            if (attempt.status() / 100 == 2) {
                first = attempt;
                break;
            }
            long waitMs = 200;
            if (attempt.retryAfterSeconds() > 0) {
                waitMs = Math.min(1_000L, attempt.retryAfterSeconds() * 1000L);
            }
            Thread.sleep(waitMs);
        }
        long elapsed = System.nanoTime() - started;
        boolean within = first != null && elapsed <= budgetNanos;
        log.info(
                "takeover {} elapsedMs={} loadS={} budgetMs={} ok={}",
                label,
                TimeUnit.NANOSECONDS.toMillis(elapsed),
                loadSeconds,
                TimeUnit.NANOSECONDS.toMillis(budgetNanos),
                within);
        try {
            ((WebServerApplicationContext) owner.context).getWebServer().start();
            owner.keeper.start();
        } catch (RuntimeException ignored) {
            log.warn("could not restart {}", owner.name);
        }
        return new Takeover(label, elapsed, loadSeconds, budgetNanos, within, first != null);
    }

    private static boolean axiomsMatch(Node holder, String projectId) {
        ProjectId id = new ProjectId(UUID.fromString(projectId));
        ProjectHandle memory = holder.registry.peek(id).orElseGet(() -> holder.registry.get(id));
        ProjectHandle reloaded = holder.factory.create(id);
        return axioms(memory.runtime().ontologies())
                .equals(axioms(reloaded.runtime().ontologies()));
    }

    private static Set<OWLAxiom> axioms(ProjectOntologies ontologies) {
        Set<OWLAxiom> collected = new HashSet<>();
        for (OntologyKey key : ontologies.keys()) {
            ontologies.axioms(key).forEach(collected::add);
        }
        return collected;
    }

    private static Node holder(Node a, Node b, ProjectId projectId) {
        if (a.ownership.heldEpoch(projectId).isPresent()) {
            return a;
        }
        if (b.ownership.heldEpoch(projectId).isPresent()) {
            return b;
        }
        try {
            a.registry.get(projectId);
            return a;
        } catch (ProjectOwnedElsewhereException elsewhere) {
            b.registry.get(projectId);
            return b;
        }
    }

    private static Node start(String name, Path dataDir) {
        int port = freePort();
        SqlProbe probe = new SqlProbe();
        ConfigurableApplicationContext context = new SpringApplicationBuilder(WpApplication.class, SqlProbeConfig.class)
                .initializers(applicationContext ->
                        applicationContext.getBeanFactory().registerSingleton("wpPocSqlProbe", probe))
                .run(
                        "--server.port=" + port,
                        "--spring.datasource.url=" + postgres.getJdbcUrl(),
                        "--spring.datasource.username=" + postgres.getUsername(),
                        "--spring.datasource.password=" + postgres.getPassword(),
                        "--wp.data-dir=" + dataDir.toAbsolutePath(),
                        "--wp.cluster.enabled=true",
                        "--wp.cluster.advertised-url=http://127.0.0.1:" + port,
                        "--wp.cluster.lease-ttl=6s",
                        "--wp.cluster.renew-interval=2s",
                        "--wp.cluster.fence-margin=1s",
                        "--wp.bootstrap.admin.username=" + ADMIN,
                        "--wp.bootstrap.admin.password=" + ADMIN_PASSWORD,
                        "--wp.bootstrap.admin.email=admin@example.com",
                        "--server.shutdown=immediate",
                        "--spring.main.banner-mode=off");
        return new Node(
                name,
                port,
                context,
                context.getBean(ProjectRuntimeRegistry.class),
                context.getBean(ClusterProjectOwnership.class),
                context.getBean(LeaseKeeper.class),
                (LeaseAppendFence) context.getBean(AppendFence.class),
                context.getBean(ProjectRuntimeFactory.class),
                probe);
    }

    private static String token(Node node) {
        RestClient rest = rest(node.port);
        Exchange exchange = exchange(
                rest,
                HttpMethod.POST,
                "/api/auth/tokens",
                Map.of("username", ADMIN, "password", ADMIN_PASSWORD, "deviceName", "poc"));
        assertThat(exchange.status()).isEqualTo(200);
        String access = JSON.readTree(exchange.body()).path("accessToken").asString();
        assertThat(access).isNotBlank();
        return access;
    }

    private static String createProject(RestClient rest, String name) {
        Exchange exchange =
                exchange(rest, HttpMethod.POST, "/api/projects", Map.of("name", name, "description", "poc"));
        assertThat(exchange.status()).as(exchange.body()).isEqualTo(201);
        return JSON.readTree(exchange.body()).path("projectId").asString();
    }

    private static String upload(RestClient rest, String name, Path file) {
        MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
        parts.add("name", name);
        parts.add("description", "poc");
        parts.add("file", new FileSystemResource(file));
        Exchange result = rest.method(HttpMethod.POST)
                .uri("/api/projects/upload")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(parts)
                .exchange((request, response) -> new Exchange(
                        response.getStatusCode().value(),
                        new String(response.getBody().readAllBytes()),
                        response.getHeaders(),
                        "",
                        -1));
        assertThat(result.status()).as(result.body()).isEqualTo(201);
        return JSON.readTree(result.body()).path("projectId").asString();
    }

    private static Path warehouseFile() {
        return TestOntologies.dir()
                .resolve("warehouse-sample.ttl")
                .toAbsolutePath()
                .normalize();
    }

    private static RestClient rest(int port) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(60));
        return RestClient.builder()
                .baseUrl("http://127.0.0.1:" + port)
                .requestFactory(factory)
                .build();
    }

    private static RestClient rest(int port, String token) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(60));
        return RestClient.builder()
                .baseUrl("http://127.0.0.1:" + port)
                .requestFactory(factory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
    }

    private static Exchange exchange(RestClient rest, HttpMethod method, String path, Object body) {
        var spec = rest.method(method).uri(path);
        if (body != null) {
            spec.contentType(MediaType.APPLICATION_JSON).body(JSON.writeValueAsString(body));
        }
        return spec.exchange((request, response) -> {
            String text = new String(response.getBody().readAllBytes());
            JsonNode json = text.isBlank() ? JSON.readTree("{}") : JSON.readTree(text);
            String iri = "";
            long revision = -1;
            JsonNode entities = json.path("entities");
            if (entities.isArray() && !entities.isEmpty()) {
                iri = entities.get(0).path("iri").asString();
            }
            if (json.path("revision").isNumber()) {
                revision = json.path("revision").asLong();
            }
            return new Exchange(response.getStatusCode().value(), text, response.getHeaders(), iri, revision);
        });
    }

    private static JdbcTemplate jdbc() {
        return new JdbcTemplate(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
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
            log.warn("close {}", node.name);
        }
    }

    private static Path writeReport(Report report) throws IOException {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        Path path;
        if (report.smoke) {
            path = Path.of("").toAbsolutePath().resolve("target").resolve("multi-instance-poc-smoke.md");
        } else {
            Path dir = repositoryRoot().resolve("docs").resolve("perf");
            Files.createDirectories(dir);
            path = nextReportPath(dir, "multi-instance-poc-" + today + ".md");
        }
        Files.createDirectories(path.getParent());
        Files.writeString(path, reportText(today, report));
        return path;
    }

    static Path nextReportPath(Path dir, String baseName) {
        Path candidate = dir.resolve(baseName);
        if (!Files.exists(candidate)) {
            return candidate;
        }
        String stem = baseName.endsWith(".md") ? baseName.substring(0, baseName.length() - 3) : baseName;
        for (int suffix = 2; ; suffix++) {
            Path next = dir.resolve(stem + "-" + suffix + ".md");
            if (!Files.exists(next)) {
                return next;
            }
        }
    }

    private static Path repositoryRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isRegularFile(dir.resolve("mvnw")) && Files.isDirectory(dir.resolve("docs"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException(
                "repository root not found from " + Path.of("").toAbsolutePath());
    }

    private static String reportText(LocalDate today, Report report) {
        StringBuilder text = new StringBuilder();
        text.append("# 集群租约 PoC（")
                .append(today)
                .append(report.smoke ? "，冒烟" : "")
                .append("）\n\n");
        text.append("两实例共用一个数据库：租约互斥、写入栅栏、崩溃接管。生成器与 P1-20 相同：");
        text.append("`SyntheticOntologyGenerator` 分支系数 4，每类 1 条 `rdfs:label`，种子 20，类数 ")
                .append(SYNTHETIC_CLASSES)
                .append("（公理数 `3 × 类数 − 1` ≈ 5 万）。\n\n");
        text.append("## 机器配置\n\n");
        text.append("| 项 | 值 |\n| --- | --- |\n");
        text.append("| CPU | ").append(cpu()).append(" |\n");
        text.append("| 逻辑处理器 | ")
                .append(Runtime.getRuntime().availableProcessors())
                .append(" |\n");
        text.append("| 内存 | ").append(memKb()).append(" kB |\n");
        text.append("| JDK | ")
                .append(System.getProperty("java.version"))
                .append(" (")
                .append(System.getProperty("java.vm.name"))
                .append(") |\n");
        text.append("| -Xmx | ").append(xmx()).append(" |\n");
        text.append("| PostgreSQL | ").append(postgres.getDockerImageName()).append(" |\n");
        text.append("| 模式 | ").append(report.smoke ? "冒烟（不判定）" : "全量").append(" |\n");
        text.append("| lease-ttl / renew / fence-margin | 6s / 2s / 1s |\n\n");
        DualWrite dual = report.dual;
        text.append("## 1. 无双写\n\n");
        text.append("| 项 | 测量值 | 门禁 | 判定 |\n| --- | --- | --- | --- |\n");
        text.append("| 修订连续 | ")
                .append(dual.contiguous)
                .append(" | 从 1 起无空洞 | ")
                .append(gate(report, dual.contiguous))
                .append(" |\n");
        text.append("| 2xx 实体恰好一条修订 | missing=")
                .append(dual.missingEntities)
                .append(" | = 0 | ")
                .append(gate(report, dual.missingEntities == 0))
                .append(" |\n");
        text.append("| 内存公理 = 日志重载 | ")
                .append(dual.axiomsMatch)
                .append(" | 相同 | ")
                .append(gate(report, dual.axiomsMatch))
                .append(" |\n");
        text.append("| 意外错误 | ")
                .append(dual.unexpectedErrors)
                .append(" | 仅 503 OWNED/MOVING 与 409 | ")
                .append(gate(report, dual.unexpectedErrors.isEmpty()))
                .append(" |\n");
        text.append("| 修订条数 | ").append(dual.revisionCount).append(" | — | — |\n\n");
        text.append("## 2. 故障接管\n\n");
        text.append("| 项目 | 耗时 | 加载 mean | 预算 ttl+load+2s | 成功 | 判定 |\n| --- | --- | --- | --- | --- | --- |\n");
        for (Takeover takeover : report.takeovers) {
            text.append("| ")
                    .append(takeover.label)
                    .append(" | ")
                    .append(String.format(Locale.ROOT, "%.3f s", takeover.elapsedNanos / 1_000_000_000d))
                    .append(" | ")
                    .append(String.format(Locale.ROOT, "%.3f s", takeover.loadSeconds))
                    .append(" | ")
                    .append(String.format(Locale.ROOT, "%.3f s", takeover.budgetNanos / 1_000_000_000d))
                    .append(" | ")
                    .append(takeover.succeeded)
                    .append(" | ")
                    .append(gate(report, takeover.withinBudget))
                    .append(" |\n");
        }
        text.append('\n');
        text.append("## 3. 强制转移期间的失败率\n\n");
        text.append("| 项 | 测量值 | 门禁 | 判定 |\n| --- | --- | --- | --- |\n");
        text.append("| 重试后最终失败 | ")
                .append(dual.finalFailuresWithRetry)
                .append(" | = 0 | ")
                .append(gate(report, dual.finalFailuresWithRetry == 0))
                .append(" |\n");
        text.append("| 不重试 503+409 占比 | ")
                .append(String.format(Locale.ROOT, "%.2f%%", dual.errorShare * 100))
                .append(" | 只记录 | — |\n");
        text.append("| 首次 2xx / 503 / 409 / 其他 | ")
                .append(dual.firstOk)
                .append(" / ")
                .append(dual.first503)
                .append(" / ")
                .append(dual.first409)
                .append(" / ")
                .append(dual.firstOther)
                .append(" | — | — |\n\n");
        Isolation isolation = report.isolation;
        text.append("## 4. 自我隔离与栅栏\n\n");
        text.append("| 项 | 测量值 | 门禁 | 判定 |\n| --- | --- | --- | --- |\n");
        text.append("| A 在 DB 到期前改为 503 | ")
                .append(isolation.aStoppedBeforeDbExpiry)
                .append(" code=")
                .append(isolation.stoppedCode)
                .append(" | 早于 DB 抢占 | ")
                .append(gate(report, isolation.aStoppedBeforeDbExpiry))
                .append(" |\n");
        text.append("| 追加前暂停后被栅栏拒绝 | ")
                .append(isolation.fenced)
                .append(" | 503 PROJECT_MOVING | ")
                .append(gate(report, isolation.fenced))
                .append(" |\n\n");
        Overhead overhead = report.overhead;
        text.append("## 5. 开销\n\n");
        text.append("| 项 | 测量值 | 门禁 | 判定 |\n| --- | --- | --- | --- |\n");
        text.append("| 持有期间 get 无 SQL | ")
                .append(overhead.getNoSql)
                .append(" | 0 条 | ")
                .append(gate(report, overhead.getNoSql))
                .append(" |\n");
        text.append("| 每次追加栅栏语句 | ")
                .append(overhead.fenceStatements)
                .append(" | = 1 | ")
                .append(gate(report, overhead.fenceStatements == 1))
                .append(" |\n");
        text.append("| 续约周期语句（1 个项目） | ")
                .append(overhead.renewOne)
                .append(" | = 2 | ")
                .append(gate(report, overhead.renewOne == 2))
                .append(" |\n");
        text.append("| 续约周期语句（20 个项目） | ")
                .append(overhead.renewTwenty)
                .append(" | = 2 | ")
                .append(gate(report, overhead.renewTwenty == 2))
                .append(" |\n\n");
        text.append("## 6. 吞吐参照（只记录）\n\n");
        text.append("| 项 | 测量值 |\n| --- | --- |\n");
        text.append("| 单实例 修订/秒 | ").append(report.throughput.single).append(" |\n");
        text.append("| 两实例各写不同项目 修订/秒（合计） | ").append(report.throughput.pair).append(" |\n\n");
        text.append("## 门禁结论\n\n");
        if (report.smoke) {
            text.append("冒烟模式，不判定通过标准。\n");
        } else {
            boolean pass = dual.contiguous
                    && dual.missingEntities == 0
                    && dual.axiomsMatch
                    && dual.unexpectedErrors.isEmpty()
                    && dual.finalFailuresWithRetry == 0
                    && isolation.aStoppedBeforeDbExpiry
                    && isolation.fenced
                    && overhead.getNoSql
                    && overhead.fenceStatements == 1
                    && overhead.renewOne == 2
                    && overhead.renewTwenty == 2
                    && report.takeovers.stream().allMatch(item -> item.withinBudget);
            text.append(pass ? "结论：第 1～5 条达标。\n" : "结论：未全部达标，见上表。\n");
        }
        text.append("\n## 测法\n\n");
        text.append("- 同一 Testcontainers PostgreSQL 上 `SpringApplicationBuilder` 启动两个 `WpApplication`；");
        text.append("`wp.cluster.enabled=true`，租期 6s / 续约 2s / 栅栏裕量 1s。\n");
        text.append("- 管理员 `wp.bootstrap.admin.*`，`POST /api/auth/tokens` 取访问令牌。\n");
        text.append("- 客户端遇 503 `PROJECT_OWNED_ELSEWHERE` / `PROJECT_MOVING` 时改发另一实例，最多 3 次，等待 `Retry-After`。\n");
        text.append("- 故障接管：停续约线程并停 Web 服务器，不关 Spring 上下文（不释放租约）。\n");
        return text.toString();
    }

    private static String gate(Report report, boolean pass) {
        if (report.smoke) {
            return "不判定";
        }
        return pass ? "达标" : "未达标";
    }

    private static String cpu() {
        try {
            return Files.readAllLines(Path.of("/proc/cpuinfo")).stream()
                    .filter(line -> line.startsWith("model name"))
                    .map(line -> line.substring(line.indexOf(':') + 1).strip())
                    .findFirst()
                    .orElse("unknown");
        } catch (IOException ex) {
            return "unknown";
        }
    }

    private static String memKb() {
        try {
            return Files.readAllLines(Path.of("/proc/meminfo")).stream()
                    .filter(line -> line.startsWith("MemTotal:"))
                    .map(line -> line.replaceAll("[^0-9]", ""))
                    .findFirst()
                    .orElse("unknown");
        } catch (IOException ex) {
            return "unknown";
        }
    }

    private static String xmx() {
        return ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .filter(argument -> argument.startsWith("-Xmx"))
                .findFirst()
                .orElse("未在 JVM 参数中出现");
    }

    @Configuration(proxyBeanMethods = false)
    static class SqlProbeConfig {
        @Bean
        BeanPostProcessor countingDataSource(SqlProbe probe) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof DataSource dataSource && !(bean instanceof CountingDataSource)) {
                        return new CountingDataSource(dataSource, probe);
                    }
                    return bean;
                }
            };
        }
    }

    static final class SqlProbe {
        private final ConcurrentLinkedQueue<SqlEvent> events = new ConcurrentLinkedQueue<>();

        void record(String sql) {
            events.add(new SqlEvent(Thread.currentThread().getName(), sql == null ? "" : sql));
        }

        int countOn(String thread) {
            int count = 0;
            for (SqlEvent event : events) {
                if (event.thread().equals(thread)) {
                    count++;
                }
            }
            return count;
        }

        int countMatching(String fragment) {
            int count = 0;
            for (SqlEvent event : events) {
                if (event.sql().toLowerCase(Locale.ROOT).contains(fragment)) {
                    count++;
                }
            }
            return count;
        }
    }

    record SqlEvent(String thread, String sql) {}

    static final class CountingDataSource extends DelegatingDataSource {
        private final SqlProbe probe;

        CountingDataSource(DataSource delegate, SqlProbe probe) {
            super(delegate);
            this.probe = probe;
        }

        @Override
        public Connection getConnection() throws java.sql.SQLException {
            return proxy(super.getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws java.sql.SQLException {
            return proxy(super.getConnection(username, password));
        }

        private Connection proxy(Connection connection) {
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class},
                    new CountingHandler(connection, probe));
        }
    }

    private static final class CountingHandler implements InvocationHandler {
        private final Object delegate;
        private final SqlProbe probe;

        CountingHandler(Object delegate, SqlProbe probe) {
            this.delegate = delegate;
            this.probe = probe;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (name.equals("unwrap") && args != null && args.length == 1 && args[0] instanceof Class<?> type) {
                if (type.isInstance(proxy)) {
                    return proxy;
                }
                return ((Wrapper) delegate).unwrap(type);
            }
            if (name.equals("isWrapperFor") && args != null && args.length == 1 && args[0] instanceof Class<?> type) {
                return type.isInstance(proxy) || ((Wrapper) delegate).isWrapperFor(type);
            }
            Object result;
            try {
                result = method.invoke(delegate, args);
            } catch (java.lang.reflect.InvocationTargetException ex) {
                throw ex.getCause();
            }
            if (result instanceof PreparedStatement || result instanceof Statement) {
                if (args != null && args.length > 0 && args[0] instanceof String sql) {
                    return proxyStatement(result, sql);
                }
                return proxyStatement(result, "");
            }
            return result;
        }

        private Object proxyStatement(Object statement, String sql) {
            Class<?> type = statement instanceof PreparedStatement ? PreparedStatement.class : Statement.class;
            return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
                String name = method.getName();
                if (name.startsWith("execute")) {
                    String recorded = sql;
                    if ((recorded == null || recorded.isBlank())
                            && args != null
                            && args.length > 0
                            && args[0] instanceof String text) {
                        recorded = text;
                    }
                    probe.record(recorded);
                }
                try {
                    return method.invoke(statement, args);
                } catch (java.lang.reflect.InvocationTargetException ex) {
                    throw ex.getCause();
                }
            });
        }
    }

    private static final class Client {
        private final Node a;
        private final Node b;
        private final RestClient restA;
        private final RestClient restB;

        Client(Node a, Node b, String token) {
            this.a = a;
            this.b = b;
            this.restA = rest(a.port, token);
            this.restB = rest(b.port, token);
        }

        RestClient preferred(Node node) {
            return node == a ? restA : restB;
        }

        Node other(Node node) {
            return node == a ? b : a;
        }

        void createEntity(Node node, String projectId, String name, boolean requireOk) {
            Exchange exchange = createEntityOnce(node, projectId, name);
            if (exchange.status() == 503) {
                exchange = retry503(other(node), projectId, name, exchange, 3);
            }
            if (requireOk) {
                assertThat(exchange.status()).as(exchange.body()).isBetween(200, 299);
            }
        }

        Exchange createEntityOnce(Node node, String projectId, String name) {
            try {
                return exchange(
                        preferred(node),
                        HttpMethod.POST,
                        "/api/projects/" + projectId + "/entities",
                        Map.of("entityType", "CLASS", "names", List.of(name), "parents", List.of(THING)));
            } catch (RuntimeException failure) {
                return new Exchange(599, failure.toString(), HttpHeaders.EMPTY, "", -1);
            }
        }

        Exchange retry503(Node standby, String projectId, String name, Exchange first, int max) {
            Exchange current = createEntityOnce(standby, projectId, name);
            if (current.status() == 599) {
                current = first;
            }
            if (current.status() / 100 == 2 || max <= 1) {
                return current;
            }
            Node next = other(standby);
            for (int attempt = 1; attempt < max && current.status() == 503; attempt++) {
                long wait = Math.min(1, Math.max(1, current.retryAfterSeconds()));
                try {
                    Thread.sleep(TimeUnit.SECONDS.toMillis(wait));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return current;
                }
                current = createEntityOnce(next, projectId, name);
                next = other(next);
            }
            return current;
        }
    }

    private record Node(
            String name,
            int port,
            ConfigurableApplicationContext context,
            ProjectRuntimeRegistry registry,
            ClusterProjectOwnership ownership,
            LeaseKeeper keeper,
            LeaseAppendFence fence,
            ProjectRuntimeFactory factory,
            SqlProbe probe) {
        Node other(Client client) {
            return client.other(this);
        }
    }

    private record Exchange(int status, String body, HttpHeaders headers, String iri, long revision) {
        String code() {
            if (body == null || body.isBlank()) {
                return "";
            }
            try {
                return JSON.readTree(body).path("code").asString();
            } catch (RuntimeException ignored) {
                return "";
            }
        }

        long retryAfterSeconds() {
            String header = headers.getFirst(HttpHeaders.RETRY_AFTER);
            if (header == null || header.isBlank()) {
                return 1;
            }
            try {
                return Long.parseLong(header.strip());
            } catch (NumberFormatException ignored) {
                return 1;
            }
        }
    }

    private record Created(String iri, long revision) {}

    private static final class ProblemDetailsAdviceCodes {
        static final String OWNED = "PROJECT_OWNED_ELSEWHERE";
        static final String MOVING = "PROJECT_MOVING";
        static final String CONFLICT = "CONCURRENT_APPEND";
    }

    private static final class Report {
        final boolean smoke;
        Overhead overhead = new Overhead(false, -1, -1, -1);
        DualWrite dual = new DualWrite(0, 0, 0, 0, 0, 0, 0, false, false, List.of(), 0);
        Isolation isolation = new Isolation(false, false, "");
        Throughput throughput = new Throughput(0, 0);
        List<Takeover> takeovers = List.of();

        Report(boolean smoke) {
            this.smoke = smoke;
        }
    }

    private record Overhead(boolean getNoSql, int fenceStatements, int renewOne, int renewTwenty) {}

    private record DualWrite(
            long firstOk,
            long first503,
            long first409,
            long firstOther,
            double errorShare,
            long finalFailuresWithRetry,
            int missingEntities,
            boolean contiguous,
            boolean axiomsMatch,
            List<String> unexpectedErrors,
            int revisionCount) {}

    private record Isolation(boolean aStoppedBeforeDbExpiry, boolean fenced, String stoppedCode) {}

    private record Throughput(long single, long pair) {}

    private record Takeover(
            String label,
            long elapsedNanos,
            double loadSeconds,
            long budgetNanos,
            boolean withinBudget,
            boolean succeeded) {}
}
