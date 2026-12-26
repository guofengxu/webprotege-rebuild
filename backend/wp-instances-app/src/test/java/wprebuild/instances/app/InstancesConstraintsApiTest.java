package wprebuild.instances.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import wprebuild.instances.rules.ProjectionContract;

/**
 * REST acceptance of ADR-016 constraint codes on {@code POST /batch}: 422, concurrent unlink, and
 * contract version 1 → 503 (P9-08).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class InstancesConstraintsApiTest {

    private static final String INSTANCES_DB = "wp_instances_constraints_api";
    private static final String PROJECTION_DB = "wp_projection_constraints_api";
    private static final UUID PROJECT_ID = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    private static final String PEPPER = "test-instances-constraints-pepper";
    private static final String BOOTSTRAP_KEY = "wpi_bootstrap_constraints_key";
    private static final String API_KEY_HEADER = "X-API-Key";
    private static final String NS = "http://example.org/wp-test/warehouse#";
    private static final String PALLET = NS + "Pallet";
    private static final String BIN = NS + "Bin";
    private static final String INVENTORY_STATUS = NS + "InventoryStatus";
    private static final String STORED_AT = NS + "storedAt";
    private static final String LOT_NO = NS + "lotNo";
    private static final String STATUS = NS + "status";
    private static final String TEMPERATURE_ZONE = NS + "temperatureZone";
    private static final String QUARANTINE = NS + "QUARANTINE";
    private static final String RELEASED = NS + "RELEASED";
    private static final String REJECTED = NS + "REJECTED";
    private static final String XSD_STRING = "http://www.w3.org/2001/XMLSchema#string";
    private static final Instant T0 = Instant.parse("2026-03-01T10:00:00Z");
    private static final Instant T1 = Instant.parse("2026-03-01T11:00:00Z");
    private static final long REV_NO = 42L;
    private static final int CONCURRENT_ROUNDS = 10;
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
        registry.add("wp.instances.datasource.url", () -> jdbcUrl(INSTANCES_DB));
        registry.add("wp.instances.datasource.username", postgres::getUsername);
        registry.add("wp.instances.datasource.password", postgres::getPassword);
        registry.add("wp.projection.datasource.url", () -> jdbcUrl(PROJECTION_DB));
        registry.add("wp.projection.datasource.username", postgres::getUsername);
        registry.add("wp.projection.datasource.password", postgres::getPassword);
    }

    @BeforeEach
    void truncateInstances() {
        jdbc().update("truncate links, instances");
    }

    @Test
    void same_batch_create_pallet_bin_stored_at_and_lot_no_returns_200() {
        String pallet = NS + "p-ok";
        String bin = NS + "b-ok";
        ResponseEntity<Map<String, Object>> response = postOk(createPallet(T0, pallet, bin, lotAttrs("LOT-1")));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(getInstance(pallet, T0).getStatusCode().value()).isEqualTo(200);
        assertThat(getInstance(bin, T0).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void missing_lot_no_returns_422_min_cardinality_and_writes_nothing() {
        String pallet = NS + "p-no-lot";
        String bin = NS + "b-no-lot";
        ResponseEntity<Map<String, Object>> response = postError(createPallet(T0, pallet, bin, "{}"));
        assertViolation(response, "MIN_CARDINALITY", LOT_NO);
        assertNotWritten(pallet, bin);
    }

    @Test
    void two_lot_no_values_return_422_max_cardinality_and_writes_nothing() {
        String pallet = NS + "p-two-lot";
        String bin = NS + "b-two-lot";
        ResponseEntity<Map<String, Object>> response = postError(createPallet(T0, pallet, bin, lotArray("A", "B")));
        assertViolation(response, "MAX_CARDINALITY", LOT_NO);
        assertNotWritten(pallet, bin);
    }

    @Test
    void pallet_without_stored_at_returns_422_min_cardinality_and_writes_nothing() {
        String pallet = NS + "p-no-link";
        ResponseEntity<Map<String, Object>> response =
                postError(batch(T0, upsertOp(pallet, PALLET, lotAttrs("LOT-1"))));
        assertViolation(response, "MIN_CARDINALITY", STORED_AT);
        assertNotWritten(pallet);
    }

    @Test
    void status_link_to_released_returns_200() {
        String pallet = NS + "p-released";
        String bin = NS + "b-released";
        String body = batch(
                T0,
                upsertOp(pallet, PALLET, lotAttrs("LOT-1")),
                upsertOp(bin, BIN, "{}"),
                linkOp(pallet, STORED_AT, bin, PALLET, BIN),
                linkOp(pallet, STATUS, RELEASED, PALLET, INVENTORY_STATUS));
        ResponseEntity<Map<String, Object>> response = postOk(body);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(getInstance(pallet, T0).getStatusCode().value()).isEqualTo(200);
        assertThat(reachable(pallet, STATUS, T0)).containsExactly(RELEASED);
    }

    @Test
    void status_link_to_unknown_iri_returns_422_not_in_enumeration() {
        String pallet = NS + "p-bad-status";
        String bin = NS + "b-bad-status";
        assertThat(postOk(createPallet(T0, pallet, bin, lotAttrs("LOT-1")))
                        .getStatusCode()
                        .value())
                .isEqualTo(200);

        String unknown = NS + "DAMAGED";
        ResponseEntity<Map<String, Object>> response =
                postError(batch(T1, linkOp(pallet, STATUS, unknown, PALLET, INVENTORY_STATUS)));
        assertViolation(response, "NOT_IN_ENUMERATION", STATUS);
        assertThat(reachable(pallet, STATUS, T1)).isEmpty();
    }

    @Test
    void upsert_new_inventory_status_member_returns_422_not_in_enumeration() {
        String extra = NS + "HOLD";
        ResponseEntity<Map<String, Object>> response = postError(batch(T0, upsertOp(extra, INVENTORY_STATUS, "{}")));
        assertViolation(response, "NOT_IN_ENUMERATION", "");
        assertNotWritten(extra);
    }

    @Test
    void temperature_zone_frozen_returns_422_not_in_enumeration() {
        String pallet = NS + "p-frozen";
        String bin = NS + "b-frozen";
        ResponseEntity<Map<String, Object>> response =
                postError(createPallet(T0, pallet, bin, lotAndTemp("LOT-1", "FROZEN")));
        assertViolation(response, "NOT_IN_ENUMERATION", TEMPERATURE_ZONE);
        assertNotWritten(pallet, bin);
    }

    @Test
    void concurrent_unlinks_of_two_stored_at_links_leave_exactly_one_open() throws Exception {
        for (int round = 0; round < CONCURRENT_ROUNDS; round++) {
            jdbc().update("truncate links, instances");
            String pallet = NS + "p-race-" + round;
            String binA = NS + "b-race-a-" + round;
            String binB = NS + "b-race-b-" + round;
            String setup = batch(
                    T0,
                    upsertOp(pallet, PALLET, lotAttrs("LOT-" + round)),
                    upsertOp(binA, BIN, "{}"),
                    upsertOp(binB, BIN, "{}"),
                    linkOp(pallet, STORED_AT, binA, PALLET, BIN),
                    linkOp(pallet, STORED_AT, binB, PALLET, BIN));
            assertThat(postOk(setup).getStatusCode().value()).isEqualTo(200);

            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<ResponseEntity<Map<String, Object>>> first =
                        pool.submit(() -> unlinkResponse(ready, go, pallet, binA));
                Future<ResponseEntity<Map<String, Object>>> second =
                        pool.submit(() -> unlinkResponse(ready, go, pallet, binB));
                if (!ready.await(15, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("unlink requests did not become ready");
                }
                go.countDown();
                ResponseEntity<Map<String, Object>> a = first.get(20, TimeUnit.SECONDS);
                ResponseEntity<Map<String, Object>> b = second.get(20, TimeUnit.SECONDS);
                assertThat(List.of(a.getStatusCode().value(), b.getStatusCode().value()))
                        .containsExactlyInAnyOrder(200, 422);
                ResponseEntity<Map<String, Object>> rejected = a.getStatusCode().value() == 422 ? a : b;
                assertViolation(rejected, "MIN_CARDINALITY", STORED_AT);
            } finally {
                pool.shutdownNow();
                if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("unlink workers did not terminate");
                }
            }
            assertThat(reachable(pallet, STORED_AT, T1)).hasSize(1);
            assertThat(countOpenLinks(pallet, STORED_AT)).isEqualTo(1);
        }
    }

    @Test
    void contract_version_one_returns_503_and_restored_version_returns_200() throws Exception {
        String pallet = NS + "p-cv";
        String bin = NS + "b-cv";
        String body = createPallet(T0, pallet, bin, lotAttrs("LOT-1"));
        try {
            setContractVersion(1);
            ResponseEntity<Map<String, Object>> mismatch = postError(body);
            assertThat(mismatch.getStatusCode().value()).isEqualTo(503);
            assertNotWritten(pallet, bin);
        } finally {
            setContractVersion(ProjectionContract.EXPECTED_VERSION);
        }
        ResponseEntity<Map<String, Object>> restored = postOk(body);
        assertThat(restored.getStatusCode().value()).isEqualTo(200);
        assertThat(getInstance(pallet, T0).getStatusCode().value()).isEqualTo(200);
    }

    private ResponseEntity<Map<String, Object>> unlinkResponse(
            CountDownLatch ready, CountDownLatch go, String pallet, String bin) throws InterruptedException {
        ready.countDown();
        if (!go.await(15, TimeUnit.SECONDS)) {
            throw new IllegalStateException("start signal missing");
        }
        return postError(batch(T1, unlinkOp(pallet, STORED_AT, bin)));
    }

    private ResponseEntity<Map<String, Object>> postOk(String body) {
        return client().post()
                .uri(batchUri(PROJECT_ID))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toEntity(MAP_BODY);
    }

    private ResponseEntity<Map<String, Object>> postError(String body) {
        return client().post()
                .uri(batchUri(PROJECT_ID))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, respBody) -> {})
                .toEntity(MAP_BODY);
    }

    private ResponseEntity<Map<String, Object>> getInstance(String iri, Instant asOf) {
        return client().get()
                .uri(instanceUri(iri, asOf))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, body) -> {})
                .toEntity(MAP_BODY);
    }

    private void assertNotWritten(String... iris) {
        for (String iri : iris) {
            ResponseEntity<Void> response = client().get()
                    .uri(instanceUri(iri, T0))
                    .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (request, body) -> {})
                    .toBodilessEntity();
            assertThat(response.getStatusCode().value()).isEqualTo(404);
            Integer rows = jdbc().queryForObject("select count(*) from instances where iri = ?", Integer.class, iri);
            assertThat(rows).isZero();
        }
    }

    private List<String> reachable(String startIri, String propertyIri, Instant asOf) {
        String body = """
                {
                  "startIri": "%s",
                  "propertyIris": ["%s"],
                  "direction": "FORWARD",
                  "maxHops": 1,
                  "asOf": "%s"
                }
                """.formatted(startIri, propertyIri, asOf);
        ResponseEntity<Map<String, Object>> response = client().post()
                .uri("http://localhost:" + port + "/api/v1/projects/" + PROJECT_ID + "/trace/reachable")
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toEntity(MAP_BODY);
        assertThat(response.getBody()).isNotNull();
        @SuppressWarnings("unchecked")
        List<String> iris = (List<String>) response.getBody().get("iris");
        assertThat(iris).isNotNull();
        return iris;
    }

    private long countOpenLinks(String subjectIri, String propertyIri) {
        Integer count = jdbc().queryForObject("""
                select count(*) from links
                where subject_iri = ? and property_iri = ? and valid_to is null
                """, Integer.class, subjectIri, propertyIri);
        return count == null ? 0 : count;
    }

    private RestClient client() {
        return RestClient.create();
    }

    private String batchUri(UUID projectId) {
        return "http://localhost:" + port + "/api/v1/projects/" + projectId + "/batch";
    }

    private URI instanceUri(String iri, Instant asOf) {
        return UriComponentsBuilder.fromUriString("http://localhost:" + port)
                .path("/api/v1/projects/{projectId}/instances")
                .queryParam("iri", iri)
                .queryParam("asOf", asOf.toString())
                .buildAndExpand(PROJECT_ID)
                .encode()
                .toUri();
    }

    private JdbcTemplate jdbc() {
        return new JdbcTemplate(instancesDataSource);
    }

    private static void assertViolation(ResponseEntity<Map<String, Object>> response, String code, String propertyIri) {
        assertThat(response.getStatusCode().value()).isEqualTo(422);
        assertThat(response.getBody()).containsKey("violations");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> violations =
                (List<Map<String, Object>>) response.getBody().get("violations");
        assertThat(violations).anySatisfy(v -> {
            assertThat(v.get("code")).isEqualTo(code);
            assertThat(v.get("propertyIri")).isEqualTo(propertyIri);
        });
    }

    private static String createPallet(Instant at, String pallet, String bin, String attributesJson) {
        return batch(
                at,
                upsertOp(pallet, PALLET, attributesJson),
                upsertOp(bin, BIN, "{}"),
                linkOp(pallet, STORED_AT, bin, PALLET, BIN));
    }

    private static String batch(Instant at, String... ops) {
        return """
                {
                  "at": "%s",
                  "ops": [
                    %s
                  ]
                }
                """.formatted(at, String.join(",\n                    ", ops));
    }

    private static String upsertOp(String iri, String classIri, String attributesJson) {
        return """
                {"op":"upsert","iri":"%s","classIri":"%s","attributesJson":%s}
                """.formatted(iri, classIri, quoteJson(attributesJson)).trim();
    }

    private static String linkOp(
            String subject, String property, String object, String subjectClass, String objectClass) {
        return """
                {"op":"link","subjectIri":"%s","propertyIri":"%s","objectIri":"%s","subjectClassIri":"%s","objectClassIri":"%s"}
                """.formatted(subject, property, object, subjectClass, objectClass)
                .trim();
    }

    private static String unlinkOp(String subject, String property, String object) {
        return """
                {"op":"unlink","subjectIri":"%s","propertyIri":"%s","objectIri":"%s"}
                """.formatted(subject, property, object).trim();
    }

    private static String lotAttrs(String lotNo) {
        return "{\"" + LOT_NO + "\":\"" + lotNo + "\"}";
    }

    private static String lotArray(String first, String second) {
        return "{\"" + LOT_NO + "\":[\"" + first + "\",\"" + second + "\"]}";
    }

    private static String lotAndTemp(String lotNo, String zone) {
        return "{\"" + LOT_NO + "\":\"" + lotNo + "\",\"" + TEMPERATURE_ZONE + "\":\"" + zone + "\"}";
    }

    private static String quoteJson(String attributesJson) {
        return "\"" + attributesJson.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static void setContractVersion(int version) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                        jdbcUrl(PROJECTION_DB), postgres.getUsername(), postgres.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("""
                    update projection.project_state
                    set contract_version = %d
                    where project_id = '%s'
                    """.formatted(version, PROJECT_ID));
        }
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

            insertEntity(statement, PALLET, "CLASS");
            insertEntity(statement, BIN, "CLASS");
            insertEntity(statement, INVENTORY_STATUS, "CLASS");
            insertEntity(statement, STORED_AT, "OBJECT_PROPERTY");
            insertEntity(statement, STATUS, "OBJECT_PROPERTY");
            insertEntity(statement, LOT_NO, "DATA_PROPERTY");
            insertEntity(statement, TEMPERATURE_ZONE, "DATA_PROPERTY");
            insertEntity(statement, QUARANTINE, "NAMED_INDIVIDUAL");
            insertEntity(statement, RELEASED, "NAMED_INDIVIDUAL");
            insertEntity(statement, REJECTED, "NAMED_INDIVIDUAL");

            statement.execute("""
                    insert into projection.property_domains (project_id, property_iri, class_iri) values
                    ('%s', '%s', '%s'),
                    ('%s', '%s', '%s'),
                    ('%s', '%s', '%s'),
                    ('%s', '%s', '%s')
                    """.formatted(
                            PROJECT_ID,
                            STORED_AT,
                            PALLET,
                            PROJECT_ID,
                            LOT_NO,
                            PALLET,
                            PROJECT_ID,
                            STATUS,
                            PALLET,
                            PROJECT_ID,
                            TEMPERATURE_ZONE,
                            PALLET));

            statement.execute("""
                    insert into projection.property_ranges (project_id, property_iri, range_iri, range_kind) values
                    ('%s', '%s', '%s', 'CLASS'),
                    ('%s', '%s', '%s', 'DATATYPE'),
                    ('%s', '%s', '%s', 'CLASS'),
                    ('%s', '%s', '%s', 'DATATYPE')
                    """.formatted(
                            PROJECT_ID,
                            STORED_AT,
                            BIN,
                            PROJECT_ID,
                            LOT_NO,
                            XSD_STRING,
                            PROJECT_ID,
                            STATUS,
                            INVENTORY_STATUS,
                            PROJECT_ID,
                            TEMPERATURE_ZONE,
                            XSD_STRING));

            statement.execute("""
                    insert into projection.class_restrictions
                        (project_id, class_iri, property_iri, property_kind, min_count, max_count, filler_iri)
                    values
                    ('%s', '%s', '%s', 'OBJECT_PROPERTY', 1, null, '%s'),
                    ('%s', '%s', '%s', 'DATA_PROPERTY', 1, 1, null)
                    """.formatted(PROJECT_ID, PALLET, STORED_AT, BIN, PROJECT_ID, PALLET, LOT_NO));

            statement.execute("""
                    insert into projection.enumeration_members
                        (project_id, owner_iri, owner_kind, enumeration_no, member_kind, member, datatype_iri)
                    values
                    ('%s', '%s', 'CLASS', 1, 'INDIVIDUAL', '%s', null),
                    ('%s', '%s', 'CLASS', 1, 'INDIVIDUAL', '%s', null),
                    ('%s', '%s', 'CLASS', 1, 'INDIVIDUAL', '%s', null),
                    ('%s', '%s', 'DATA_PROPERTY', 1, 'LITERAL', 'COLD_2_8', '%s'),
                    ('%s', '%s', 'DATA_PROPERTY', 1, 'LITERAL', 'AMBIENT', '%s')
                    """.formatted(
                            PROJECT_ID,
                            INVENTORY_STATUS,
                            QUARANTINE,
                            PROJECT_ID,
                            INVENTORY_STATUS,
                            RELEASED,
                            PROJECT_ID,
                            INVENTORY_STATUS,
                            REJECTED,
                            PROJECT_ID,
                            TEMPERATURE_ZONE,
                            XSD_STRING,
                            PROJECT_ID,
                            TEMPERATURE_ZONE,
                            XSD_STRING));
        }
    }

    private static void insertEntity(Statement statement, String iri, String type) throws Exception {
        statement.execute("""
                insert into projection.entities (project_id, iri, entity_type, deprecated)
                values ('%s', '%s', '%s', false)
                """.formatted(PROJECT_ID, iri, type));
    }

    private static String jdbcUrl(String database) {
        return postgres.getJdbcUrl().replaceFirst("/[^/]+$", "/" + database);
    }
}
