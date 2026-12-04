package wprebuild.instances.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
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
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import wprebuild.instances.InstanceRecord;
import wprebuild.instances.InstanceStore;
import wprebuild.instances.LinkRecord;

/** Read and trace API acceptance tests (P6-60). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class InstancesReadApiTest {

    private static final String INSTANCES_DB = "wp_instances_read_api";
    private static final String PROJECTION_DB = "wp_projection_read_api";
    private static final UUID PROJECT_ID = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    private static final UUID OTHER_PROJECT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String PEPPER = "test-instances-read-pepper";
    private static final String BOOTSTRAP_KEY = "wpi_bootstrap_read_test_key";
    private static final String API_KEY_HEADER = "X-API-Key";
    private static final String NS = "http://example.org/wp-test/warehouse#";
    private static final String BATCH = NS + "batch1";
    private static final String TRAY = NS + "tray1";
    private static final String SLOT = NS + "slot1";
    private static final String CELL = NS + "cell1";
    private static final String CONTAINS = NS + "contains";
    private static final String LOCATED_IN = NS + "locatedIn";
    private static final String PART_OF = NS + "partOf";
    private static final Instant T0 = Instant.parse("2026-03-01T10:00:00Z");
    private static final Instant T1 = Instant.parse("2026-03-01T11:00:00Z");
    private static final Instant T2 = Instant.parse("2026-03-01T12:00:00Z");
    private static final ParameterizedTypeReference<Map<String, Object>> MAP_BODY =
            new ParameterizedTypeReference<>() {};

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @LocalServerPort
    private int port;

    @Autowired
    @Qualifier("instancesDataSource")
    private DataSource instancesDataSource;

    @Autowired
    private InstanceStore store;

    @BeforeAll
    static void createDatabases() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("create database " + INSTANCES_DB);
            statement.execute("create database " + PROJECTION_DB);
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
    void missing_api_key_returns_401_on_get() {
        seedChain();
        ResponseEntity<Void> response = client().get()
                .uri(instanceUri(PROJECT_ID, BATCH, T1))
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, body) -> {})
                .toBodilessEntity();
        assertThat(response.getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void missing_api_key_returns_401_on_trace() {
        ResponseEntity<Void> response = client().post()
                .uri(traceUri(PROJECT_ID, "reachable"))
                .contentType(MediaType.APPLICATION_JSON)
                .body(reachableBody(BATCH, List.of(CONTAINS), "FORWARD", 2, T1))
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, body) -> {})
                .toBodilessEntity();
        assertThat(response.getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void wrong_project_id_returns_403_on_get() {
        seedChain();
        ResponseEntity<Void> response = client().get()
                .uri(instanceUri(OTHER_PROJECT, BATCH, T1))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, body) -> {})
                .toBodilessEntity();
        assertThat(response.getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void wrong_project_id_returns_403_on_follow() {
        seedChain();
        ResponseEntity<Void> response = client().post()
                .uri(traceUri(OTHER_PROJECT, "follow"))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(followBody(BATCH, T1))
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, body) -> {})
                .toBodilessEntity();
        assertThat(response.getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void get_returns_instance_at_as_of() {
        seedChain();
        ResponseEntity<Map<String, Object>> response = client().get()
                .uri(instanceUri(PROJECT_ID, BATCH, T1))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .retrieve()
                .toEntity(MAP_BODY);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).containsEntry("iri", BATCH);
        assertThat(response.getBody()).containsEntry("classIri", NS + "Batch");
        assertThat(response.getBody()).containsEntry("source", "wcs");
        assertThat(((Number) response.getBody().get("ontologyRev")).longValue()).isEqualTo(1L);
    }

    @Test
    void get_missing_instance_returns_404() {
        ResponseEntity<Void> response = client().get()
                .uri(instanceUri(PROJECT_ID, NS + "missing", T1))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, body) -> {})
                .toBodilessEntity();
        assertThat(response.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void get_retired_instance_at_later_as_of_returns_404() {
        seedChain();
        store.retire(BATCH, T2);
        ResponseEntity<Void> response = client().get()
                .uri(instanceUri(PROJECT_ID, BATCH, T2))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, body) -> {})
                .toBodilessEntity();
        assertThat(response.getStatusCode().value()).isEqualTo(404);
        ResponseEntity<Map<String, Object>> historical = client().get()
                .uri(instanceUri(PROJECT_ID, BATCH, T1))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .retrieve()
                .toEntity(MAP_BODY);
        assertThat(historical.getStatusCode().value()).isEqualTo(200);
        assertThat(historical.getBody()).containsEntry("iri", BATCH);
    }

    @Test
    void follow_three_hops_returns_the_path() {
        seedChain();
        ResponseEntity<Map<String, Object>> response = client().post()
                .uri(traceUri(PROJECT_ID, "follow"))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(followBody(BATCH, T1))
                .retrieve()
                .toEntity(MAP_BODY);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().get("paths")).isEqualTo(List.of(List.of(BATCH, TRAY, SLOT, CELL)));
    }

    @Test
    void reachable_returns_iris_within_hops() {
        seedChain();
        ResponseEntity<Map<String, Object>> response = client().post()
                .uri(traceUri(PROJECT_ID, "reachable"))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(reachableBody(BATCH, List.of(CONTAINS, LOCATED_IN), "FORWARD", 2, T1))
                .retrieve()
                .toEntity(MAP_BODY);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        @SuppressWarnings("unchecked")
        List<String> iris = (List<String>) response.getBody().get("iris");
        assertThat(iris).containsExactlyInAnyOrder(TRAY, SLOT);
    }

    @Test
    void max_hops_above_limit_returns_400() {
        ResponseEntity<Map<String, Object>> response = client().post()
                .uri(traceUri(PROJECT_ID, "reachable"))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(reachableBody(BATCH, List.of(CONTAINS), "FORWARD", 6, T1))
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, body) -> {})
                .toEntity(MAP_BODY);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void follow_path_above_limit_returns_400() {
        StringBuilder steps = new StringBuilder();
        for (int i = 0; i < 9; i++) {
            if (i > 0) {
                steps.append(',');
            }
            steps.append("{\"propertyIri\":\"").append(CONTAINS).append("\",\"direction\":\"FORWARD\"}");
        }
        String body = """
                {"startIri":"%s","path":[%s],"asOf":"%s"}
                """.formatted(BATCH, steps, T1);
        ResponseEntity<Map<String, Object>> response = client().post()
                .uri(traceUri(PROJECT_ID, "follow"))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, bodyResp) -> {})
                .toEntity(MAP_BODY);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void reachable_null_property_iri_returns_400() {
        String body = """
                {"startIri":"%s","propertyIris":[null],"direction":"FORWARD","maxHops":1,"asOf":"%s"}
                """.formatted(BATCH, T1);
        ResponseEntity<Map<String, Object>> response = client().post()
                .uri(traceUri(PROJECT_ID, "reachable"))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, ignored) -> {})
                .toEntity(MAP_BODY);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void follow_null_path_step_returns_400() {
        String body = """
                {"startIri":"%s","path":[null],"asOf":"%s"}
                """.formatted(BATCH, T1);
        ResponseEntity<Map<String, Object>> response = client().post()
                .uri(traceUri(PROJECT_ID, "follow"))
                .header(API_KEY_HEADER, BOOTSTRAP_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, ignored) -> {})
                .toEntity(MAP_BODY);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }

    private void seedChain() {
        store.upsert(new InstanceRecord(BATCH, NS + "Batch", "{}", "wcs", 1), T0);
        store.upsert(new InstanceRecord(TRAY, NS + "Tray", "{}", "wcs", 1), T0);
        store.upsert(new InstanceRecord(SLOT, NS + "Slot", "{}", "wcs", 1), T0);
        store.upsert(new InstanceRecord(CELL, NS + "Cell", "{}", "wcs", 1), T0);
        store.link(new LinkRecord(BATCH, CONTAINS, TRAY), T0);
        store.link(new LinkRecord(TRAY, LOCATED_IN, SLOT), T0);
        store.link(new LinkRecord(SLOT, PART_OF, CELL), T0);
    }

    private URI instanceUri(UUID projectId, String iri, Instant asOf) {
        return UriComponentsBuilder.fromUriString("http://localhost:" + port)
                .path("/api/v1/projects/{projectId}/instances")
                .queryParam("iri", iri)
                .queryParam("asOf", asOf.toString())
                .buildAndExpand(projectId)
                .encode()
                .toUri();
    }

    private String traceUri(UUID projectId, String op) {
        return "http://localhost:" + port + "/api/v1/projects/" + projectId + "/trace/" + op;
    }

    private static String reachableBody(
            String startIri, List<String> propertyIris, String direction, int maxHops, Instant asOf) {
        String props = propertyIris.stream()
                .map(iri -> "\"" + iri + "\"")
                .reduce((a, b) -> a + "," + b)
                .orElse("");
        return """
                {
                  "startIri": "%s",
                  "propertyIris": [%s],
                  "direction": "%s",
                  "maxHops": %d,
                  "asOf": "%s"
                }
                """.formatted(startIri, props, direction, maxHops, asOf);
    }

    private static String followBody(String startIri, Instant asOf) {
        return """
                {
                  "startIri": "%s",
                  "path": [
                    {"propertyIri": "%s", "direction": "FORWARD"},
                    {"propertyIri": "%s", "direction": "FORWARD"},
                    {"propertyIri": "%s", "direction": "FORWARD"}
                  ],
                  "asOf": "%s"
                }
                """.formatted(startIri, CONTAINS, LOCATED_IN, PART_OF, asOf);
    }

    private RestClient client() {
        return RestClient.create();
    }

    private JdbcTemplate jdbc() {
        return new JdbcTemplate(instancesDataSource);
    }

    private static String jdbcUrl(String database) {
        return postgres.getJdbcUrl().replaceFirst("/[^/]+$", "/" + database);
    }
}
