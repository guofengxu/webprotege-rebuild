package wprebuild.instances.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import wprebuild.instances.rules.ProjectionContract;

/**
 * End-to-end HTTP batch-write benchmark (P6-62). Skipped unless {@code -Dbench=true}. Smoke mode:
 * {@code -Dbench.smoke=true}. Measures real HTTP (random port), not MockMvc. Does not change {@code
 * src/main}.
 *
 * <p>Callers: Surefire {@code -Dtest=InstancesNetworkWriteBenchmark} (card acceptance) and {@link
 * InstancesNetworkWriteReportPathTest} for {@link #nextReportPath(Path, String)}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@EnabledIfSystemProperty(named = "bench", matches = "true")
class InstancesNetworkWriteBenchmark {

    private static final Logger log = LoggerFactory.getLogger(InstancesNetworkWriteBenchmark.class);

    private static final String INSTANCES_DB = "wp_instances_net_write_bench";
    private static final String PROJECTION_DB = "wp_projection_net_write_bench";
    private static final UUID PROJECT_ID = UUID.fromString("bbbbbbbb-cccc-dddd-eeee-ffffffffffff");
    private static final String PEPPER = "test-instances-net-write-pepper";
    private static final String BOOTSTRAP_KEY = "wpi_bootstrap_net_write_bench_key";
    private static final String API_KEY_HEADER = "X-API-Key";
    private static final String NS = "http://example.org/wp-test/warehouse#";
    private static final String PALLET = NS + "Pallet";
    private static final String STORAGE_LOCATION = NS + "StorageLocation";
    private static final String LOCATION = NS + "Location";
    private static final String HANDLING_UNIT = NS + "HandlingUnit";
    private static final String STORED_AT = NS + "storedAt";
    private static final String CODE = NS + "code";
    private static final long REV_NO = 42L;
    private static final Instant CLOCK_BASE = Instant.parse("2026-01-01T00:00:00Z");

    private static final int WARMUP = 20;
    private static final int SMOKE_WARMUP = 5;
    private static final long DURATION_MS = 30_000L;
    private static final long SMOKE_DURATION_MS = 3_000L;
    private static final int OPS_PER_BATCH = 1;
    private static final long P95_LIMIT_NANOS = 100L * 1_000_000L;

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @LocalServerPort
    private int port;

    @Autowired
    @Qualifier("instancesDataSource")
    private DataSource instancesDataSource;

    @BeforeAll
    static void createDatabasesAndSeedProjection() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("create database " + INSTANCES_DB);
            statement.execute("create database " + PROJECTION_DB);
        }
        try (Connection connection =
                DriverManager.getConnection(jdbcUrl(PROJECTION_DB), postgres.getUsername(), postgres.getPassword())) {
            applyProjectionSchema(connection);
            seedProjection(connection);
        }
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("wp.instances.project-id", PROJECT_ID::toString);
        registry.add("wp.instances.api-key-pepper", () -> PEPPER);
        registry.add("wp.instances.bootstrap-api-key", () -> BOOTSTRAP_KEY);
        registry.add("wp.instances.datasource.url", () -> jdbcUrl(INSTANCES_DB));
        registry.add("wp.instances.datasource.username", postgres::getUsername);
        registry.add("wp.instances.datasource.password", postgres::getPassword);
        registry.add("wp.projection.datasource.url", () -> jdbcUrl(PROJECTION_DB));
        registry.add("wp.projection.datasource.username", postgres::getUsername);
        registry.add("wp.projection.datasource.password", postgres::getPassword);
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.MINUTES)
    void writes_the_network_write_benchmark_report() throws Exception {
        boolean smoke = Boolean.getBoolean("bench.smoke");
        int warmup = smoke ? SMOKE_WARMUP : WARMUP;
        long durationMs = smoke ? SMOKE_DURATION_MS : DURATION_MS;

        JdbcTemplate jdbc = new JdbcTemplate(instancesDataSource);
        String postgresVersion = jdbc.queryForObject("show server_version", String.class);
        Map<String, String> pgSettings = readPgSettings(jdbc);

        RestClient client =
                RestClient.builder().baseUrl("http://127.0.0.1:" + port).build();
        AtomicLong seq = new AtomicLong();

        for (int i = 0; i < warmup; i++) {
            postBatch(client, seq);
        }

        WriteRun run = measure(client, seq, durationMs);
        Path report = writeReport(run, postgresVersion, pgSettings, smoke);
        assertThat(report).isRegularFile();
        String reportText = Files.readString(report);
        assertThat(reportText).contains("门禁结论", "单批 p95", "失败率", "吞吐");

        if (smoke) {
            assertThat(report.getFileName().toString()).isEqualTo("instances-network-write-smoke.md");
            assertThat(reportText).contains("冒烟模式不判定门禁");
            log.info("smoke report {} (gates not asserted)", report);
            return;
        }

        assertThat(report.getFileName().toString())
                .matches("instances-network-write-\\d{4}-\\d{2}-\\d{2}(-\\d+)?\\.md");
        List<String> failures = gateFailures(run);
        assertThat(failures)
                .withFailMessage("network write gates missed after report %s: %s", report, failures)
                .isEmpty();
        log.info("report {} gates pass", report);
    }

    private WriteRun measure(RestClient client, AtomicLong seq, long durationMs) {
        List<Long> latencies = new ArrayList<>();
        LongAdder failures = new LongAdder();
        Map<String, LongAdder> failuresByType = new LinkedHashMap<>();
        Instant wallStart = Instant.now();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMs);
        while (System.nanoTime() < deadline) {
            long start = System.nanoTime();
            BatchResult result = postBatch(client, seq);
            long elapsed = System.nanoTime() - start;
            if (result.success()) {
                latencies.add(elapsed);
            } else {
                failures.increment();
                failuresByType
                        .computeIfAbsent(result.label(), key -> new LongAdder())
                        .increment();
            }
        }
        Instant wallEnd = Instant.now();
        long[] nanos = latencies.stream().mapToLong(Long::longValue).toArray();
        double seconds = Math.max(0.001d, (wallEnd.toEpochMilli() - wallStart.toEpochMilli()) / 1000d);
        long ops = latencies.size();
        double throughput = ops / seconds;
        Map<String, Long> failureDetail = new LinkedHashMap<>();
        failuresByType.forEach((key, value) -> failureDetail.put(key, value.sum()));
        return new WriteRun(
                ops,
                failures.sum(),
                Map.copyOf(failureDetail),
                throughput,
                percentile(nanos, 0.50d),
                percentile(nanos, 0.95d),
                percentile(nanos, 0.99d),
                maxOf(nanos),
                durationMs,
                seconds);
    }

    private BatchResult postBatch(RestClient client, AtomicLong seq) {
        String body = batchBody(seq.incrementAndGet());
        try {
            ResponseEntity<Void> response = client.post()
                    .uri("/api/v1/projects/{projectId}/batch", PROJECT_ID)
                    .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (request, respBody) -> {})
                    .toBodilessEntity();
            int status = response.getStatusCode().value();
            if (status == 200) {
                return BatchResult.okResult();
            }
            return BatchResult.failResult("HTTP " + status);
        } catch (RuntimeException ex) {
            return BatchResult.failResult(ex.getClass().getSimpleName());
        }
    }

    private static String batchBody(long n) {
        Instant at = CLOCK_BASE.plusMillis(n);
        String iri = NS + "pallet-" + n;
        return """
                {
                  "at": "%s",
                  "source": "bench",
                  "ops": [
                    {"op":"upsert","iri":"%s","classIri":"%s","attributesJson":"{}"}
                  ]
                }
                """.formatted(at, iri, PALLET);
    }

    private Path writeReport(WriteRun run, String postgresVersion, Map<String, String> pgSettings, boolean smoke)
            throws IOException {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        Path report;
        if (smoke) {
            report = Path.of("").toAbsolutePath().resolve("target").resolve("instances-network-write-smoke.md");
        } else {
            Path dir = repositoryRoot().resolve("docs").resolve("perf");
            report = nextReportPath(dir, "instances-network-write-" + today + ".md");
        }
        Files.createDirectories(report.getParent());
        Files.writeString(report, reportText(today, run, postgresVersion, pgSettings, smoke));
        return report;
    }

    private static String reportText(
            LocalDate today, WriteRun run, String postgresVersion, Map<String, String> pgSettings, boolean smoke) {
        StringBuilder text = new StringBuilder();
        text.append("# 实例库网络写入基准（").append(today);
        if (smoke) {
            text.append("，冒烟");
        }
        text.append("）\n\n");
        text.append("测量 `POST /api/v1/projects/{projectId}/batch` 的端到端单批延迟")
                .append("（含 JSON 序列化、API Key 认证、规则校验、落库）。")
                .append("本卡只测量，不改 `src/main`。\n\n");

        text.append("## 机器配置\n\n");
        text.append("| 项 | 值 |\n| --- | --- |\n");
        text.append("| CPU | ").append(cpuModel()).append(" |\n");
        text.append("| 逻辑处理器 | ")
                .append(Runtime.getRuntime().availableProcessors())
                .append(" |\n");
        text.append("| 内存 | ").append(memoryTotal()).append(" |\n");
        text.append("| JDK | ")
                .append(System.getProperty("java.version"))
                .append(" (")
                .append(System.getProperty("java.vm.name"))
                .append(") |\n");
        text.append("| -Xmx | ").append(xmxArgument()).append(" |\n");
        text.append("| PostgreSQL | ").append(postgresVersion).append(" (Testcontainers postgres:18) |\n");
        for (Map.Entry<String, String> entry : pgSettings.entrySet()) {
            text.append("| ")
                    .append(entry.getKey())
                    .append(" | ")
                    .append(entry.getValue())
                    .append(" |\n");
        }

        text.append("\n## 工作负载\n\n");
        text.append("| 项 | 值 |\n| --- | --- |\n");
        text.append("| 模式 | ").append(smoke ? "冒烟" : "全量").append(" |\n");
        text.append("| 传输 | 真实 HTTP（`WebEnvironment.RANDOM_PORT` + `RestClient`） |\n");
        text.append("| 认证 | `X-API-Key` 引导密钥；不带 `Idempotency-Key` |\n");
        text.append("| 并发 | 单线程顺序发送 |\n");
        text.append("| 每批 ops | ").append(OPS_PER_BATCH).append("（upsert Pallet） |\n");
        text.append("| 预热 | ").append(smoke ? SMOKE_WARMUP : WARMUP).append(" 批 |\n");
        text.append("| 采样持续 | ").append(run.durationMs()).append(" ms |\n");
        text.append("| 墙钟 | ")
                .append(String.format(Locale.ROOT, "%.3f 秒", run.wallSeconds()))
                .append(" |\n");

        text.append("\n## 结果\n\n");
        text.append("| 项 | 值 | 门禁 | 判定 |\n| --- | --- | --- | --- |\n");
        text.append("| 成功批次数 | ").append(grouped(run.ops())).append(" | — | — |\n");
        text.append("| 吞吐 | ")
                .append(String.format(Locale.ROOT, "%.1f 批/秒", run.throughput()))
                .append(" | 只记录 | — |\n");
        text.append("| 单批 p50 | ").append(millis(run.p50Nanos())).append(" | — | — |\n");
        text.append("| 单批 p95 | ")
                .append(millis(run.p95Nanos()))
                .append(" | ≤ 100 毫秒 | ")
                .append(smoke ? "冒烟" : mark(run.p95Nanos() <= P95_LIMIT_NANOS))
                .append(" |\n");
        text.append("| 单批 p99 | ").append(millis(run.p99Nanos())).append(" | — | — |\n");
        text.append("| 单批 max | ").append(millis(run.maxNanos())).append(" | — | — |\n");
        long totalAttempts = run.ops() + run.failures();
        double failureRate = totalAttempts == 0 ? 0d : (100d * run.failures() / totalAttempts);
        text.append("| 失败次数 | ").append(grouped(run.failures())).append(" | — | — |\n");
        text.append("| 失败率 | ")
                .append(String.format(Locale.ROOT, "%.2f%%", failureRate))
                .append("（失败 ÷ (成功 + 失败)） | = 0 | ")
                .append(smoke ? "冒烟" : mark(run.failures() == 0))
                .append(" |\n");
        if (!run.failuresByType().isEmpty()) {
            text.append("| 失败明细 | ");
            boolean firstFailure = true;
            for (Map.Entry<String, Long> entry : run.failuresByType().entrySet()) {
                if (!firstFailure) {
                    text.append("；");
                }
                firstFailure = false;
                text.append(entry.getKey()).append("=").append(entry.getValue());
            }
            text.append(" | — | — |\n");
        }

        text.append("\n## 门禁结论\n\n");
        if (smoke) {
            text.append("冒烟模式不判定门禁。\n");
        } else {
            List<String> failures = gateFailures(run);
            text.append("| 项 | 测量值 | 判定 |\n| --- | --- | --- |\n");
            text.append("| 单批 p95 | ")
                    .append(millis(run.p95Nanos()))
                    .append(" | ")
                    .append(mark(run.p95Nanos() <= P95_LIMIT_NANOS))
                    .append(" |\n");
            text.append("| 失败率 | ")
                    .append(String.format(Locale.ROOT, "%.2f%%", failureRate))
                    .append(" | ")
                    .append(mark(run.failures() == 0))
                    .append(" |\n");
            text.append("| 吞吐 | ")
                    .append(String.format(Locale.ROOT, "%.1f 批/秒", run.throughput()))
                    .append(" | 只记录 |\n\n");
            if (failures.isEmpty()) {
                text.append("结论：门禁达标。\n");
            } else {
                text.append("结论：存在未达标项：").append(String.join("；", failures)).append("。\n");
            }
        }

        text.append("\n## 测法\n\n");
        text.append("- 服务：`wp-instances-app` 以 `RANDOM_PORT` 启动，经 `RestClient` 访问 ")
                .append("`http://127.0.0.1:{port}/api/v1/projects/{projectId}/batch`；")
                .append("不使用 MockMvc。\n");
        text.append("- 认证：引导 API Key；请求体每次新建 JSON 字符串（客户端序列化），服务端再反序列化。\n");
        text.append("- 每批 1 条 `upsert`（新 Pallet IRI，业务时钟从 ").append(CLOCK_BASE).append(" 起每次 +1 ms），避免同 IRI 回拨。\n");
        text.append("- 预热 ")
                .append(smoke ? SMOKE_WARMUP : WARMUP)
                .append(" 批后，单线程连续发送 ")
                .append(smoke ? (SMOKE_DURATION_MS / 1000) : (DURATION_MS / 1000))
                .append(" 秒；p50/p95/p99/max 用最近秩，只计 HTTP 200。\n");
        text.append("- 全量门禁：单批 p95 ≤ 100 ms 且失败率 = 0；吞吐只记录。冒烟写 `target/` 且不判定。\n");
        return text.toString();
    }

    private static List<String> gateFailures(WriteRun run) {
        List<String> failures = new ArrayList<>();
        if (run.p95Nanos() > P95_LIMIT_NANOS) {
            failures.add("单批 p95 " + millis(run.p95Nanos()) + " > 100 毫秒");
        }
        if (run.failures() != 0) {
            long totalAttempts = run.ops() + run.failures();
            double failureRate = totalAttempts == 0 ? 0d : (100d * run.failures() / totalAttempts);
            failures.add("失败率 " + String.format(Locale.ROOT, "%.2f%%", failureRate) + " ≠ 0");
        }
        return failures;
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

    private static Map<String, String> readPgSettings(JdbcTemplate jdbc) {
        List<String> names = List.of(
                "shared_buffers", "work_mem", "effective_cache_size", "random_page_cost", "jit", "autovacuum_naptime");
        Map<String, String> settings = new LinkedHashMap<>();
        for (String name : names) {
            settings.put(name, jdbc.queryForObject("show " + name, String.class));
        }
        return Map.copyOf(settings);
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

    private static String cpuModel() {
        return firstMatchingLine(Path.of("/proc/cpuinfo"), "model name", "unknown");
    }

    private static String memoryTotal() {
        return firstMatchingLine(Path.of("/proc/meminfo"), "MemTotal:", "unknown");
    }

    private static String firstMatchingLine(Path file, String prefix, String fallback) {
        try (Stream<String> lines = Files.lines(file)) {
            return lines.filter(line -> line.startsWith(prefix))
                    .map(line -> {
                        int colon = line.indexOf(':');
                        return colon < 0
                                ? line.trim()
                                : line.substring(colon + 1).trim();
                    })
                    .findFirst()
                    .orElse(fallback);
        } catch (IOException ex) {
            return fallback;
        }
    }

    private static String xmxArgument() {
        return ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .filter(argument -> argument.startsWith("-Xmx"))
                .findFirst()
                .orElse("未在 JVM 参数中出现");
    }

    private static long percentile(long[] samples, double fraction) {
        if (samples.length == 0) {
            return 0L;
        }
        long[] sorted = samples.clone();
        Arrays.sort(sorted);
        int rank = (int) Math.ceil(fraction * sorted.length);
        return sorted[Math.max(0, rank - 1)];
    }

    private static long maxOf(long[] samples) {
        if (samples.length == 0) {
            return 0L;
        }
        long max = samples[0];
        for (long sample : samples) {
            if (sample > max) {
                max = sample;
            }
        }
        return max;
    }

    private static String millis(long nanos) {
        return String.format(Locale.ROOT, "%.2f 毫秒", nanos / 1_000_000d);
    }

    private static String grouped(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    private static String mark(boolean ok) {
        return ok ? "达标" : "未达标";
    }

    private static void applyProjectionSchema(Connection connection) throws Exception {
        Path v5 = Path.of("..", "wp-app", "src", "main", "resources", "db", "migration", "V5__projection_schema.sql")
                .toAbsolutePath()
                .normalize();
        Path v9 = Path.of(
                        "..",
                        "wp-app",
                        "src",
                        "main",
                        "resources",
                        "db",
                        "migration",
                        "V9__projection_contract_version.sql")
                .toAbsolutePath()
                .normalize();
        Path v17 = Path.of(
                        "..",
                        "wp-app",
                        "src",
                        "main",
                        "resources",
                        "db",
                        "migration",
                        "V17__projection_constraints.sql")
                .toAbsolutePath()
                .normalize();
        try (Statement statement = connection.createStatement()) {
            statement.execute(Files.readString(v5));
            statement.execute(Files.readString(v9));
            statement.execute(Files.readString(v17));
        }
    }

    private static void seedProjection(Connection connection) throws Exception {
        try (Statement statement = connection.createStatement()) {
            Timestamp now = Timestamp.from(Instant.parse("2026-03-01T09:00:00Z"));
            statement.execute("""
                    insert into projection.project_state
                        (project_id, rev_no, rebuilt_at, updated_at, contract_version)
                    values ('%s', %d, '%s', '%s', %d)
                    """.formatted(PROJECT_ID, REV_NO, now, now, ProjectionContract.EXPECTED_VERSION));

            insertEntity(statement, HANDLING_UNIT, "CLASS", false);
            insertEntity(statement, PALLET, "CLASS", false);
            insertEntity(statement, LOCATION, "CLASS", false);
            insertEntity(statement, STORAGE_LOCATION, "CLASS", false);
            insertEntity(statement, STORED_AT, "OBJECT_PROPERTY", false);
            insertEntity(statement, CODE, "DATA_PROPERTY", false);

            statement.execute("""
                    insert into projection.hierarchy_edges (project_id, hierarchy, child_iri, parent_iri) values
                    ('%s', 'CLASS', '%s', '%s'),
                    ('%s', 'CLASS', '%s', '%s')
                    """.formatted(PROJECT_ID, STORAGE_LOCATION, LOCATION, PROJECT_ID, PALLET, HANDLING_UNIT));

            statement.execute("""
                    insert into projection.property_domains (project_id, property_iri, class_iri) values
                    ('%s', '%s', '%s'),
                    ('%s', '%s', '%s')
                    """.formatted(PROJECT_ID, STORED_AT, HANDLING_UNIT, PROJECT_ID, CODE, LOCATION));

            statement.execute("""
                    insert into projection.property_ranges (project_id, property_iri, range_iri, range_kind) values
                    ('%s', '%s', '%s', 'CLASS'),
                    ('%s', '%s', '%s', 'DATATYPE')
                    """.formatted(
                    PROJECT_ID, STORED_AT, LOCATION, PROJECT_ID, CODE, "http://www.w3.org/2001/XMLSchema#string"));
        }
    }

    private static void insertEntity(Statement statement, String iri, String type, boolean deprecated)
            throws Exception {
        statement.execute("""
                insert into projection.entities (project_id, iri, entity_type, deprecated)
                values ('%s', '%s', '%s', %s)
                """.formatted(PROJECT_ID, iri, type, deprecated));
    }

    private static String jdbcUrl(String database) {
        return postgres.getJdbcUrl().replaceFirst("/[^/]+$", "/" + database);
    }

    private record BatchResult(boolean success, String label) {
        static BatchResult okResult() {
            return new BatchResult(true, "OK");
        }

        static BatchResult failResult(String label) {
            return new BatchResult(false, label);
        }
    }

    private record WriteRun(
            long ops,
            long failures,
            Map<String, Long> failuresByType,
            double throughput,
            long p50Nanos,
            long p95Nanos,
            long p99Nanos,
            long maxNanos,
            long durationMs,
            double wallSeconds) {}
}
