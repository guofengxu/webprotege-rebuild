package wprebuild.instances.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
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
 * Optional {@code Idempotency-Key} on batch writes (P6-64): replay, 409 on fingerprint mismatch
 * or in-flight claim, no-key regression.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class InstancesIdempotencyTest {

    private static final String INSTANCES_DB = "wp_instances_idempotency";
    private static final String PROJECTION_DB = "wp_projection_idempotency";
    private static final UUID PROJECT_ID = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    private static final String PEPPER = "test-instances-idempotency-pepper";
    private static final String BOOTSTRAP_KEY = "wpi_bootstrap_idempotency_key";
    private static final String SECOND_KEY = "wpi_second_idempotency_key";
    private static final String API_KEY_HEADER = "X-API-Key";
    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    private static final String NS = "http://example.org/wp-test/warehouse#";
    private static final String PALLET = NS + "Pallet";
    private static final Instant T0 = Instant.parse("2026-03-01T10:00:00Z");
    private static final long REV_NO = 42L;
    private static final ParameterizedTypeReference<Map<String, Object>> MAP_BODY =
            new ParameterizedTypeReference<>() {};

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
        registry.add("wp.instances.idempotency-ttl", () -> "PT24H");
        registry.add("wp.instances.datasource.url", () -> jdbcUrl(INSTANCES_DB));
        registry.add("wp.instances.datasource.username", postgres::getUsername);
        registry.add("wp.instances.datasource.password", postgres::getPassword);
        registry.add("wp.projection.datasource.url", () -> jdbcUrl(PROJECTION_DB));
        registry.add("wp.projection.datasource.username", postgres::getUsername);
        registry.add("wp.projection.datasource.password", postgres::getPassword);
    }

    @BeforeEach
    void truncateAndInsertSecondKey() {
        jdbc().update("truncate links, instances, idempotency_keys");
        String secondHash = new InstancesApiKeyHasher(PEPPER).hash(SECOND_KEY);
        jdbc().update("""
                        insert into api_keys (id, name, key_hash, created_at, revoked_at)
                        values (?, 'second', ?, now(), null)
                        on conflict (key_hash) do nothing
                        """, UUID.fromString("11111111-2222-3333-4444-555555555555"), secondHash);
    }

    @Test
    void same_key_same_body_replays_first_response_without_rewriting() {
        String body = upsertBody(T0, NS + "p-replay", PALLET, "{}");
        ResponseEntity<Map<String, Object>> first = postWithKey(BOOTSTRAP_KEY, "retry-1", body);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(first.getBody()).containsEntry("applied", 1);
        assertThat(countInstances()).isEqualTo(1);

        jdbc().update("truncate links, instances");
        assertThat(countInstances()).isZero();

        ResponseEntity<Map<String, Object>> second = postWithKey(BOOTSTRAP_KEY, "retry-1", body);
        assertThat(second.getStatusCode().value()).isEqualTo(200);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(countInstances()).isZero();
    }

    @Test
    void same_key_different_body_returns_409_and_does_not_apply_second_write() {
        String firstBody = upsertBody(T0, NS + "p-first", PALLET, "{}");
        assertThat(postWithKey(BOOTSTRAP_KEY, "conflict-1", firstBody)
                        .getStatusCode()
                        .value())
                .isEqualTo(200);

        String secondBody = upsertBody(T0, NS + "p-second", PALLET, "{}");
        ResponseEntity<Map<String, Object>> conflict = postWithKeyError(BOOTSTRAP_KEY, "conflict-1", secondBody);
        assertThat(conflict.getStatusCode().value()).isEqualTo(409);
        assertThat(conflict.getBody()).containsKey("error");
        assertThat(jdbc().queryForObject(
                                "select count(*) from instances where iri = ?", Integer.class, NS + "p-second"))
                .isZero();
        assertThat(countInstances()).isEqualTo(1);
    }

    @Test
    void missing_idempotency_key_applies_each_request() {
        assertThat(postOk(upsertBody(T0, NS + "p-a", PALLET, "{}"))
                        .getStatusCode()
                        .value())
                .isEqualTo(200);
        assertThat(postOk(upsertBody(T0, NS + "p-b", PALLET, "{}"))
                        .getStatusCode()
                        .value())
                .isEqualTo(200);
        assertThat(countInstances()).isEqualTo(2);
        Integer storedKeys = jdbc().queryForObject("select count(*) from idempotency_keys", Integer.class);
        assertThat(storedKeys).isZero();
    }

    @Test
    void keys_are_isolated_per_api_key() {
        String bodyOne = upsertBody(T0, NS + "p-key1", PALLET, "{}");
        String bodyTwo = upsertBody(T0, NS + "p-key2", PALLET, "{}");
        assertThat(postWithKey(BOOTSTRAP_KEY, "shared-key", bodyOne)
                        .getStatusCode()
                        .value())
                .isEqualTo(200);
        assertThat(postWithKey(SECOND_KEY, "shared-key", bodyTwo)
                        .getStatusCode()
                        .value())
                .isEqualTo(200);
        assertThat(countInstances()).isEqualTo(2);
    }

    @Test
    void expired_key_can_be_reused_with_a_different_body() {
        String firstBody = upsertBody(T0, NS + "p-old", PALLET, "{}");
        assertThat(postWithKey(BOOTSTRAP_KEY, "stale-key", firstBody)
                        .getStatusCode()
                        .value())
                .isEqualTo(200);
        jdbc().update(
                        "update idempotency_keys set created_at = ? where idem_key = ?",
                        Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")),
                        "stale-key");

        String secondBody = upsertBody(T0, NS + "p-new", PALLET, "{}");
        ResponseEntity<Map<String, Object>> reused = postWithKey(BOOTSTRAP_KEY, "stale-key", secondBody);
        assertThat(reused.getStatusCode().value()).isEqualTo(200);
        assertThat(jdbc().queryForObject("select count(*) from instances where iri = ?", Integer.class, NS + "p-new"))
                .isEqualTo(1);
    }

    @Test
    void in_flight_claim_returns_409_and_does_not_apply() {
        String body = upsertBody(T0, NS + "p-inflight", PALLET, "{}");
        String path = "/api/v1/projects/" + PROJECT_ID + "/batch";
        jdbc().update("""
                insert into idempotency_keys
                    (api_key_id, idem_key, request_hash, response_status, response_body, created_at)
                values (?, ?, ?, 0, null, now())
                """, bootstrapApiKeyId(), "in-flight-1", sha256Hex(path, body.getBytes(StandardCharsets.UTF_8)));

        ResponseEntity<Map<String, Object>> conflict = postWithKeyError(BOOTSTRAP_KEY, "in-flight-1", body);
        assertThat(conflict.getStatusCode().value()).isEqualTo(409);
        assertThat(conflict.getBody()).containsEntry("error", "idempotency key is already in progress");
        assertThat(countInstances()).isZero();
    }

    @Test
    void replays_first_validation_error() {
        String body = """
                {
                  "at": "%s",
                  "ops": [
                    {"op":"upsert","iri":"%s","classIri":"%s","attributesJson":"{}"}
                  ]
                }
                """.formatted(T0, NS + "bad", NS + "NoSuchClass");
        ResponseEntity<Map<String, Object>> first = postWithKeyError(BOOTSTRAP_KEY, "err-1", body);
        assertThat(first.getStatusCode().value()).isEqualTo(422);
        assertThat(first.getBody()).containsKey("violations");

        ResponseEntity<Map<String, Object>> second = postWithKeyError(BOOTSTRAP_KEY, "err-1", body);
        assertThat(second.getStatusCode().value()).isEqualTo(422);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(countInstances()).isZero();
    }

    private ResponseEntity<Map<String, Object>> postOk(String body) {
        return client().post()
                .uri(batchUri())
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toEntity(MAP_BODY);
    }

    private ResponseEntity<Map<String, Object>> postWithKey(String apiKey, String idempotencyKey, String body) {
        return client().post()
                .uri(batchUri())
                .header(API_KEY_HEADER, apiKey)
                .header(IDEMPOTENCY_HEADER, idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toEntity(MAP_BODY);
    }

    private ResponseEntity<Map<String, Object>> postWithKeyError(String apiKey, String idempotencyKey, String body) {
        return client().post()
                .uri(batchUri())
                .header(API_KEY_HEADER, apiKey)
                .header(IDEMPOTENCY_HEADER, idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, respBody) -> {})
                .toEntity(MAP_BODY);
    }

    private RestClient client() {
        return RestClient.create();
    }

    private String batchUri() {
        return "http://localhost:" + port + "/api/v1/projects/" + PROJECT_ID + "/batch";
    }

    private static String upsertBody(Instant at, String iri, String classIri, String attributesJson) {
        return """
                {
                  "at": "%s",
                  "ops": [
                    {"op":"upsert","iri":"%s","classIri":"%s","attributesJson":%s}
                  ]
                }
                """.formatted(at, iri, classIri, quoteJson(attributesJson));
    }

    private static String quoteJson(String attributesJson) {
        return "\"" + attributesJson.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private UUID bootstrapApiKeyId() {
        return jdbc().queryForObject("select id from api_keys where name = 'bootstrap'", UUID.class);
    }

    private static String sha256Hex(String requestUri, byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(requestUri.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(body);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required", ex);
        }
    }

    private JdbcTemplate jdbc() {
        return new JdbcTemplate(instancesDataSource);
    }

    private long countInstances() {
        Integer count = jdbc().queryForObject("select count(*) from instances", Integer.class);
        return count == null ? 0 : count;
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

            insertEntity(statement, NS + "HandlingUnit", "CLASS", false);
            insertEntity(statement, PALLET, "CLASS", false);

            statement.execute("""
                    insert into projection.hierarchy_edges (project_id, hierarchy, child_iri, parent_iri) values
                    ('%s', 'CLASS', '%s', '%s')
                    """.formatted(PROJECT_ID, PALLET, NS + "HandlingUnit"));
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
}
