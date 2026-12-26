package wprebuild.instances.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import wprebuild.instances.InstanceRecord;
import wprebuild.instances.InstanceSchema;
import wprebuild.instances.InstanceStore;
import wprebuild.instances.LinkRecord;
import wprebuild.instances.PostWriteCheck;
import wprebuild.instances.rules.ConstraintRules.EnumerationRow;
import wprebuild.instances.rules.ConstraintRules.FunctionalProperty;
import wprebuild.instances.rules.PropertyRange.RangeKind;

@Testcontainers
class ObjectCardinalityTest {

    private static final String NS = "http://example.org/p9-06#";
    private static final String PALLET = NS + "Pallet";
    private static final String EURO_PALLET = NS + "EuroPallet";
    private static final String LOCATION = NS + "Location";
    private static final String BIN = NS + "Bin";
    private static final String COLD_BIN = NS + "ColdBin";
    private static final String NAMED_BIN = NS + "NamedBin";
    private static final String WIDGET = NS + "Widget";
    private static final String OWNER = NS + "Owner";
    private static final String STORED_AT = NS + "storedAt";
    private static final String LOCATED_AT = NS + "locatedAt";
    private static final String HAS_OWNER = NS + "hasOwner";
    private static final String CODE = NS + "code";
    private static final String BIN_A = NS + "BinA";
    private static final String BIN_B = NS + "BinB";
    private static final String XSD_STRING = "http://www.w3.org/2001/XMLSchema#string";
    private static final Instant T0 = Instant.parse("2026-03-01T10:00:00Z");
    private static final Instant T1 = Instant.parse("2026-03-01T11:00:00Z");
    private static final UUID PROJECT_ID = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    private static final long REV_NO = 9L;

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    private static DataSource projectionDs;
    private static DataSource instanceDs;
    private static ValidationRules projectionRules;

    private InstanceStore store;
    private ValidatingInstanceWriter writer;

    @BeforeAll
    static void createDatabases() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("create database wp_projection");
            statement.execute("create database wp_instances");
        }
        projectionDs = dataSource("wp_projection");
        instanceDs = dataSource("wp_instances");
        applyProjectionSchema(projectionDs);
        InstanceSchema.migrate(instanceDs);
        seedProjection(projectionDs);
        projectionRules = new ProjectionRuleSource(projectionDs).load(PROJECT_ID);
    }

    @BeforeEach
    void setUp() throws Exception {
        truncateInstances();
        store = new InstanceStore(instanceDs);
        writer = new ValidatingInstanceWriter(store, projectionRules);
    }

    @Test
    void new_pallet_without_stored_at_is_rejected_and_not_persisted() throws Exception {
        assertMinCardinality(
                () -> writer.applyBatch(List.of(new BatchOp.Upsert(instance(NS + "p1", PALLET))), T0),
                NS + "p1",
                STORED_AT,
                1,
                0);
        assertThat(store.find(NS + "p1", T0)).isEmpty();
        assertThat(countRows("instances")).isZero();
    }

    @Test
    void new_pallet_with_stored_at_bin_in_same_batch_succeeds() {
        writer.applyBatch(
                List.of(
                        new BatchOp.Upsert(instance(NS + "p1", PALLET)),
                        new BatchOp.Upsert(instance(NS + "b1", BIN)),
                        link(NS + "p1", STORED_AT, NS + "b1", PALLET, BIN)),
                T0);
        assertThat(store.find(NS + "p1", T0)).isPresent();
        assertThat(countOpenLinks(NS + "p1", STORED_AT)).isEqualTo(1);
    }

    @Test
    void unlink_of_last_stored_at_is_rejected_and_link_stays_open() throws Exception {
        writer.applyBatch(
                List.of(
                        new BatchOp.Upsert(instance(NS + "p1", PALLET)),
                        new BatchOp.Upsert(instance(NS + "b1", BIN)),
                        link(NS + "p1", STORED_AT, NS + "b1", PALLET, BIN)),
                T0);

        assertMinCardinality(
                () -> writer.applyBatch(
                        List.of(new BatchOp.Unlink(new LinkRecord(NS + "p1", STORED_AT, NS + "b1"))), T1),
                NS + "p1",
                STORED_AT,
                1,
                0);
        assertThat(countOpenLinks(NS + "p1", STORED_AT)).isEqualTo(1);
    }

    @Test
    void retire_of_linked_bin_touches_pallet_and_rolls_back() throws Exception {
        writer.applyBatch(
                List.of(
                        new BatchOp.Upsert(instance(NS + "p1", PALLET)),
                        new BatchOp.Upsert(instance(NS + "b1", BIN)),
                        link(NS + "p1", STORED_AT, NS + "b1", PALLET, BIN)),
                T0);

        assertMinCardinality(
                () -> writer.applyBatch(List.of(new BatchOp.Retire(NS + "b1")), T1), NS + "p1", STORED_AT, 1, 0);
        assertThat(store.find(NS + "b1", T1)).isPresent();
        assertThat(countOpenLinks(NS + "p1", STORED_AT)).isEqualTo(1);
    }

    @Test
    void max_one_rejects_second_link() throws Exception {
        ValidatingInstanceWriter maxWriter = new ValidatingInstanceWriter(store, maxOneRules());
        maxWriter.applyBatch(
                List.of(
                        new BatchOp.Upsert(instance(NS + "w1", WIDGET)),
                        new BatchOp.Upsert(instance(NS + "loc1", LOCATION)),
                        link(NS + "w1", LOCATED_AT, NS + "loc1", WIDGET, LOCATION)),
                T0);

        assertMaxCardinality(
                () -> maxWriter.applyBatch(
                        List.of(
                                new BatchOp.Upsert(instance(NS + "loc2", LOCATION)),
                                link(NS + "w1", LOCATED_AT, NS + "loc2", WIDGET, LOCATION)),
                        T1),
                NS + "w1",
                LOCATED_AT,
                1,
                2);
        assertThat(countOpenLinks(NS + "w1", LOCATED_AT)).isEqualTo(1);
    }

    @Test
    void functional_object_property_rejects_second_link() throws Exception {
        ValidatingInstanceWriter functionalWriter = new ValidatingInstanceWriter(store, functionalRules());
        functionalWriter.applyBatch(
                List.of(
                        new BatchOp.Upsert(instance(NS + "w1", WIDGET)),
                        new BatchOp.Upsert(instance(NS + "o1", OWNER)),
                        link(NS + "w1", HAS_OWNER, NS + "o1", WIDGET, OWNER)),
                T0);

        assertMaxCardinality(
                () -> functionalWriter.applyBatch(
                        List.of(
                                new BatchOp.Upsert(instance(NS + "o2", OWNER)),
                                link(NS + "w1", HAS_OWNER, NS + "o2", WIDGET, OWNER)),
                        T1),
                NS + "w1",
                HAS_OWNER,
                1,
                2);
        assertThat(countOpenLinks(NS + "w1", HAS_OWNER)).isEqualTo(1);
    }

    @Test
    void max_and_functional_apply_when_subject_has_no_instance_row() throws Exception {
        ValidatingInstanceWriter maxWriter = new ValidatingInstanceWriter(store, maxOneRules());
        maxWriter.link(new LinkRecord(NS + "ghost-w", LOCATED_AT, NS + "loc1"), WIDGET, LOCATION, T0);
        assertThat(store.find(NS + "ghost-w", T0)).isEmpty();

        assertMaxCardinality(
                () -> maxWriter.link(new LinkRecord(NS + "ghost-w", LOCATED_AT, NS + "loc2"), WIDGET, LOCATION, T1),
                NS + "ghost-w",
                LOCATED_AT,
                1,
                2);
        assertThat(countOpenLinks(NS + "ghost-w", LOCATED_AT)).isEqualTo(1);

        ValidatingInstanceWriter functionalWriter = new ValidatingInstanceWriter(store, functionalRules());
        functionalWriter.link(new LinkRecord(NS + "ghost-f", HAS_OWNER, NS + "o1"), WIDGET, OWNER, T0);
        assertMaxCardinality(
                () -> functionalWriter.link(new LinkRecord(NS + "ghost-f", HAS_OWNER, NS + "o2"), WIDGET, OWNER, T1),
                NS + "ghost-f",
                HAS_OWNER,
                1,
                2);
        assertThat(countOpenLinks(NS + "ghost-f", HAS_OWNER)).isEqualTo(1);
    }

    @Test
    void qualified_filler_counts_bin_subclass_not_other_class_or_missing_iri() throws Exception {
        writer.applyBatch(
                List.of(
                        new BatchOp.Upsert(instance(NS + "p-cold", PALLET)),
                        new BatchOp.Upsert(instance(NS + "cold1", COLD_BIN)),
                        link(NS + "p-cold", STORED_AT, NS + "cold1", PALLET, COLD_BIN)),
                T0);
        assertThat(store.find(NS + "p-cold", T0)).isPresent();

        assertMinCardinality(
                () -> writer.applyBatch(
                        List.of(
                                new BatchOp.Upsert(instance(NS + "p-loc", PALLET)),
                                new BatchOp.Upsert(instance(NS + "loc1", LOCATION)),
                                link(NS + "p-loc", STORED_AT, NS + "loc1", PALLET, LOCATION)),
                        T0),
                NS + "p-loc",
                STORED_AT,
                1,
                0);
        assertThat(store.find(NS + "p-loc", T0)).isEmpty();

        assertMinCardinality(
                () -> writer.applyBatch(
                        List.of(
                                new BatchOp.Upsert(instance(NS + "p-ghost", PALLET)),
                                link(NS + "p-ghost", STORED_AT, NS + "missing-bin", PALLET, BIN)),
                        T0),
                NS + "p-ghost",
                STORED_AT,
                1,
                0);
        assertThat(store.find(NS + "p-ghost", T0)).isEmpty();
    }

    @Test
    void qualified_filler_counts_enumeration_member_of_bin_subclass() {
        writer.applyBatch(
                List.of(
                        new BatchOp.Upsert(instance(NS + "p-enum", PALLET)),
                        link(NS + "p-enum", STORED_AT, BIN_A, PALLET, NAMED_BIN)),
                T0);
        assertThat(store.find(NS + "p-enum", T0)).isPresent();
        assertThat(store.find(BIN_A, T0)).isEmpty();
        assertThat(countOpenLinks(NS + "p-enum", STORED_AT)).isEqualTo(1);
    }

    @Test
    void changing_object_class_away_from_bin_rechecks_incoming_subject() throws Exception {
        writer.applyBatch(
                List.of(
                        new BatchOp.Upsert(instance(NS + "p1", PALLET)),
                        new BatchOp.Upsert(instance(NS + "b1", BIN)),
                        link(NS + "p1", STORED_AT, NS + "b1", PALLET, BIN)),
                T0);

        assertMinCardinality(() -> writer.upsert(instance(NS + "b1", LOCATION), T1), NS + "p1", STORED_AT, 1, 0);
        assertThat(store.find(NS + "b1", T1).orElseThrow().classIri()).isEqualTo(BIN);
    }

    @Test
    void touching_pallet_via_data_property_upsert_still_requires_stored_at() throws Exception {
        store.upsert(instance(NS + "p1", PALLET), T0);

        assertMinCardinality(
                () -> writer.upsert(
                        new InstanceRecord(NS + "p1", PALLET, "{\"" + CODE + "\": \"P-1\"}", "wcs", 0L), T1),
                NS + "p1",
                STORED_AT,
                1,
                0);
        assertThat(store.find(NS + "p1", T1).orElseThrow().attributesJson()).isEqualTo("{}");
    }

    @Test
    void subclass_inherits_parent_object_restriction() throws Exception {
        assertMinCardinality(
                () -> writer.applyBatch(List.of(new BatchOp.Upsert(instance(NS + "euro1", EURO_PALLET))), T0),
                NS + "euro1",
                STORED_AT,
                1,
                0);

        writer.applyBatch(
                List.of(
                        new BatchOp.Upsert(instance(NS + "euro2", EURO_PALLET)),
                        new BatchOp.Upsert(instance(NS + "b1", BIN)),
                        link(NS + "euro2", STORED_AT, NS + "b1", EURO_PALLET, BIN)),
                T0);
        assertThat(store.find(NS + "euro2", T0)).isPresent();
    }

    @Test
    void no_object_cardinality_rules_skips_advisory_lock() {
        List<String> sql = new ArrayList<>();
        ValidatingInstanceWriter recording =
                new ValidatingInstanceWriter(new InstanceStore(recordingDataSource(instanceDs, sql)), noObjectRules());

        recording.applyBatch(List.of(new BatchOp.Upsert(instance(NS + "p1", PALLET))), T0);

        assertThat(sql).noneMatch(ObjectCardinalityTest::isLockSql);
        assertThat(postWriteSql(sql)).isEmpty();
        assertThat(store.find(NS + "p1", T0)).isPresent();
    }

    @Test
    void unqualified_rules_use_exactly_three_post_write_statements_for_200_subjects() {
        ValidationRules unqualified = unqualifiedMinRules();
        ValidatingInstanceWriter seedWriter = new ValidatingInstanceWriter(store, unqualified);
        List<BatchOp> seed = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            String pallet = NS + "p/" + i;
            String bin = NS + "b/" + i;
            seed.add(new BatchOp.Upsert(instance(pallet, PALLET)));
            seed.add(new BatchOp.Upsert(instance(bin, BIN)));
            seed.add(link(pallet, STORED_AT, bin, PALLET, BIN));
        }
        seedWriter.applyBatch(seed, T0);

        List<String> sql = new ArrayList<>();
        ValidatingInstanceWriter recording =
                new ValidatingInstanceWriter(new InstanceStore(recordingDataSource(instanceDs, sql)), unqualified);
        List<BatchOp> touch = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            touch.add(new BatchOp.Upsert(instance(NS + "p/" + i, PALLET)));
        }
        recording.applyBatch(touch, T1);

        assertThat(postWriteSql(sql)).hasSize(3);
        assertThat(postWriteSql(sql)).noneMatch(ObjectCardinalityTest::isIncomingSql);
    }

    @Test
    void qualified_rules_with_upsert_use_exactly_four_post_write_statements() {
        List<BatchOp> seed = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            String pallet = NS + "qp/" + i;
            String bin = NS + "qb/" + i;
            seed.add(new BatchOp.Upsert(instance(pallet, PALLET)));
            seed.add(new BatchOp.Upsert(instance(bin, BIN)));
            seed.add(link(pallet, STORED_AT, bin, PALLET, BIN));
        }
        writer.applyBatch(seed, T0);

        List<String> sql = new ArrayList<>();
        ValidatingInstanceWriter recording =
                new ValidatingInstanceWriter(new InstanceStore(recordingDataSource(instanceDs, sql)), projectionRules);
        List<BatchOp> touch = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            touch.add(new BatchOp.Upsert(instance(NS + "qp/" + i, PALLET)));
        }
        recording.applyBatch(touch, T1);

        List<String> checkSql = postWriteSql(sql);
        assertThat(checkSql).hasSize(4);
        assertThat(checkSql).anyMatch(ObjectCardinalityTest::isIncomingSql);
        assertThat(checkSql).anyMatch(ObjectCardinalityTest::isLockSql);
    }

    @Test
    void single_link_is_rejected_through_validating_writer_routing() throws Exception {
        ValidatingInstanceWriter maxWriter = new ValidatingInstanceWriter(store, maxOneRules());
        maxWriter.link(new LinkRecord(NS + "w1", LOCATED_AT, NS + "loc1"), WIDGET, LOCATION, T0);

        assertMaxCardinality(
                () -> maxWriter.link(new LinkRecord(NS + "w1", LOCATED_AT, NS + "loc2"), WIDGET, LOCATION, T1),
                NS + "w1",
                LOCATED_AT,
                1,
                2);
        assertThat(countOpenLinks(NS + "w1", LOCATED_AT)).isEqualTo(1);
    }

    @Test
    void concurrent_unlinks_of_two_stored_at_links_leave_exactly_one_open() throws Exception {
        ValidationRules minOne = unqualifiedMinRules();
        for (int round = 0; round < 20; round++) {
            truncateInstances();
            String pallet = NS + "p-race-" + round;
            String binA = NS + "b-race-a-" + round;
            String binB = NS + "b-race-b-" + round;
            ValidatingInstanceWriter setup = new ValidatingInstanceWriter(store, minOne);
            setup.applyBatch(
                    List.of(
                            new BatchOp.Upsert(instance(pallet, PALLET)),
                            new BatchOp.Upsert(instance(binA, BIN)),
                            new BatchOp.Upsert(instance(binB, BIN)),
                            link(pallet, STORED_AT, binA, PALLET, BIN),
                            link(pallet, STORED_AT, binB, PALLET, BIN)),
                    T0);

            CountDownLatch entered = new CountDownLatch(2);
            Function<ValidationRules, PostWriteCheck> factory = rules -> (connection, touched) -> {
                entered.countDown();
                try {
                    if (!entered.await(15, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("peer did not reach post-write check");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                new ObjectCardinalityCheck(rules).verify(connection, touched);
            };
            ValidatingInstanceWriter racing = new ValidatingInstanceWriter(store, minOne, factory);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<Boolean> first =
                        pool.submit(() -> unlinkOrRejected(racing, new LinkRecord(pallet, STORED_AT, binA)));
                Future<Boolean> second =
                        pool.submit(() -> unlinkOrRejected(racing, new LinkRecord(pallet, STORED_AT, binB)));
                boolean aOk = first.get(20, TimeUnit.SECONDS);
                boolean bOk = second.get(20, TimeUnit.SECONDS);
                assertThat(List.of(aOk, bOk)).containsExactlyInAnyOrder(true, false);
            } finally {
                pool.shutdownNow();
            }
            assertThat(countOpenLinks(pallet, STORED_AT)).isEqualTo(1);
        }
    }

    @Test
    void write_transaction_isolation_is_read_committed() {
        AtomicInteger isolation = new AtomicInteger();
        Function<ValidationRules, PostWriteCheck> factory = rules -> (connection, touched) -> {
            isolation.set(connection.getTransactionIsolation());
            new ObjectCardinalityCheck(rules).verify(connection, touched);
        };
        ValidatingInstanceWriter checking = new ValidatingInstanceWriter(store, projectionRules, factory);
        checking.applyBatch(
                List.of(
                        new BatchOp.Upsert(instance(NS + "p1", PALLET)),
                        new BatchOp.Upsert(instance(NS + "b1", BIN)),
                        link(NS + "p1", STORED_AT, NS + "b1", PALLET, BIN)),
                T0);
        assertThat(isolation.get()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
    }

    private static boolean unlinkOrRejected(ValidatingInstanceWriter racing, LinkRecord link) {
        try {
            racing.applyBatch(List.of(new BatchOp.Unlink(link)), T1);
            return true;
        } catch (InstanceValidationException e) {
            assertThat(e.violations()).anySatisfy(v -> assertThat(v.code()).isEqualTo("MIN_CARDINALITY"));
            return false;
        }
    }

    private static void assertMinCardinality(
            ThrowingRunnable action, String subject, String property, int min, int actual) {
        assertThatThrownBy(action::run)
                .isInstanceOf(InstanceValidationException.class)
                .satisfies(ex -> assertCardinality(
                        ((InstanceValidationException) ex).violations(),
                        "MIN_CARDINALITY",
                        subject,
                        property,
                        "min",
                        min,
                        actual));
    }

    private static void assertMaxCardinality(
            ThrowingRunnable action, String subject, String property, int max, int actual) {
        assertThatThrownBy(action::run)
                .isInstanceOf(InstanceValidationException.class)
                .satisfies(ex -> assertCardinality(
                        ((InstanceValidationException) ex).violations(),
                        "MAX_CARDINALITY",
                        subject,
                        property,
                        "max",
                        max,
                        actual));
    }

    private static void assertCardinality(
            List<Violation> violations,
            String code,
            String subject,
            String property,
            String bound,
            int expected,
            int actual) {
        assertThat(violations).anySatisfy(v -> {
            assertThat(v.code()).isEqualTo(code);
            assertThat(v.subjectIri()).isEqualTo(subject);
            assertThat(v.propertyIri()).isEqualTo(property);
            assertThat(v.message()).contains(property, bound + " " + expected, String.valueOf(actual));
        });
    }

    private static BatchOp.Link link(
            String subject, String property, String object, String subjectClass, String objectClass) {
        return new BatchOp.Link(new LinkRecord(subject, property, object), subjectClass, objectClass);
    }

    private static InstanceRecord instance(String iri, String classIri) {
        return new InstanceRecord(iri, classIri, "{}", "wcs", 0L);
    }

    private static ValidationRules maxOneRules() {
        return rules(b -> {
            b.cls(WIDGET, LOCATION, OWNER);
            b.obj(LOCATED_AT, HAS_OWNER);
            b.domain(LOCATED_AT, WIDGET);
            b.classRange(LOCATED_AT, LOCATION);
            b.max(WIDGET, LOCATED_AT, 1);
        });
    }

    private static ValidationRules functionalRules() {
        return rules(b -> {
            b.cls(WIDGET, OWNER);
            b.obj(HAS_OWNER);
            b.domain(HAS_OWNER, WIDGET);
            b.classRange(HAS_OWNER, OWNER);
            b.functionalObject(HAS_OWNER);
        });
    }

    private static ValidationRules noObjectRules() {
        return rules(b -> {
            b.cls(PALLET);
            b.data(CODE);
            b.range(CODE, XSD_STRING);
        });
    }

    private static ValidationRules unqualifiedMinRules() {
        return rules(b -> {
            b.cls(PALLET, BIN, LOCATION);
            b.obj(STORED_AT);
            b.parent(BIN, LOCATION);
            b.domain(STORED_AT, PALLET);
            b.classRange(STORED_AT, LOCATION);
            b.min(PALLET, STORED_AT, 1);
        });
    }

    private static ValidationRules rules(Consumer<RulesBuilder> spec) {
        RulesBuilder builder = new RulesBuilder();
        spec.accept(builder);
        return builder.build();
    }

    private static DataSource dataSource(String database) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(jdbcUrl(database));
        ds.setUser(postgres.getUsername());
        ds.setPassword(postgres.getPassword());
        return ds;
    }

    private static String jdbcUrl(String database) {
        String base = postgres.getJdbcUrl();
        int slash = base.lastIndexOf('/');
        return base.substring(0, slash + 1) + database;
    }

    private static void applyProjectionSchema(DataSource dataSource) throws Exception {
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
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(Files.readString(v5));
            statement.execute(Files.readString(v9));
            statement.execute(Files.readString(v17));
        }
    }

    private static void seedProjection(DataSource dataSource) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            Timestamp now = Timestamp.from(Instant.parse("2026-03-01T09:00:00Z"));
            statement.execute("""
                    insert into projection.project_state
                        (project_id, rev_no, rebuilt_at, updated_at, contract_version)
                    values ('%s', %d, '%s', '%s', %d)
                    """.formatted(PROJECT_ID, REV_NO, now, now, ProjectionContract.EXPECTED_VERSION));

            insertEntity(statement, PALLET, "CLASS");
            insertEntity(statement, EURO_PALLET, "CLASS");
            insertEntity(statement, LOCATION, "CLASS");
            insertEntity(statement, BIN, "CLASS");
            insertEntity(statement, COLD_BIN, "CLASS");
            insertEntity(statement, NAMED_BIN, "CLASS");
            insertEntity(statement, WIDGET, "CLASS");
            insertEntity(statement, OWNER, "CLASS");
            insertEntity(statement, STORED_AT, "OBJECT_PROPERTY");
            insertEntity(statement, LOCATED_AT, "OBJECT_PROPERTY");
            insertEntity(statement, HAS_OWNER, "OBJECT_PROPERTY");
            insertEntity(statement, CODE, "DATA_PROPERTY");

            statement.execute("""
                    insert into projection.hierarchy_edges (project_id, hierarchy, child_iri, parent_iri) values
                    ('%s', 'CLASS', '%s', '%s'),
                    ('%s', 'CLASS', '%s', '%s'),
                    ('%s', 'CLASS', '%s', '%s'),
                    ('%s', 'CLASS', '%s', '%s')
                    """.formatted(
                            PROJECT_ID,
                            EURO_PALLET,
                            PALLET,
                            PROJECT_ID,
                            BIN,
                            LOCATION,
                            PROJECT_ID,
                            COLD_BIN,
                            BIN,
                            PROJECT_ID,
                            NAMED_BIN,
                            BIN));

            statement.execute("""
                    insert into projection.property_domains (project_id, property_iri, class_iri) values
                    ('%s', '%s', '%s'),
                    ('%s', '%s', '%s'),
                    ('%s', '%s', '%s')
                    """.formatted(
                            PROJECT_ID, STORED_AT, PALLET, PROJECT_ID, LOCATED_AT, WIDGET, PROJECT_ID, CODE, PALLET));

            statement.execute("""
                    insert into projection.property_ranges (project_id, property_iri, range_iri, range_kind) values
                    ('%s', '%s', '%s', 'CLASS'),
                    ('%s', '%s', '%s', 'CLASS'),
                    ('%s', '%s', '%s', 'DATATYPE')
                    """.formatted(
                    PROJECT_ID, STORED_AT, LOCATION, PROJECT_ID, LOCATED_AT, LOCATION, PROJECT_ID, CODE, XSD_STRING));

            statement.execute("""
                    insert into projection.class_restrictions
                        (project_id, class_iri, property_iri, property_kind, min_count, max_count, filler_iri)
                    values
                    ('%s', '%s', '%s', 'OBJECT_PROPERTY', 1, null, '%s'),
                    ('%s', '%s', '%s', 'OBJECT_PROPERTY', null, 1, null)
                    """.formatted(PROJECT_ID, PALLET, STORED_AT, BIN, PROJECT_ID, WIDGET, LOCATED_AT));

            statement.execute("""
                    insert into projection.functional_properties (project_id, property_iri, property_kind) values
                    ('%s', '%s', 'OBJECT_PROPERTY')
                    """.formatted(PROJECT_ID, HAS_OWNER));

            statement.execute("""
                    insert into projection.enumeration_members
                        (project_id, owner_iri, owner_kind, enumeration_no, member_kind, member, datatype_iri)
                    values
                    ('%s', '%s', 'CLASS', 1, 'INDIVIDUAL', '%s', null),
                    ('%s', '%s', 'CLASS', 1, 'INDIVIDUAL', '%s', null)
                    """.formatted(PROJECT_ID, NAMED_BIN, BIN_A, PROJECT_ID, NAMED_BIN, BIN_B));
        }
    }

    private static void insertEntity(Statement statement, String iri, String type) throws Exception {
        statement.execute("""
                insert into projection.entities (project_id, iri, entity_type, deprecated)
                values ('%s', '%s', '%s', false)
                """.formatted(PROJECT_ID, iri, type));
    }

    private void truncateInstances() throws Exception {
        try (Connection connection = instanceDs.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("truncate links, instances");
        }
    }

    private long countRows(String table) throws Exception {
        try (Connection connection = instanceDs.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("select count(*) from " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long countOpenLinks(String subjectIri, String propertyIri) {
        String sql = """
                select count(*) from links
                where subject_iri = ? and property_iri = ? and valid_to is null
                """;
        try (Connection connection = instanceDs.getConnection();
                var ps = connection.prepareStatement(sql)) {
            ps.setString(1, subjectIri);
            ps.setString(2, propertyIri);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static DataSource recordingDataSource(DataSource inner, List<String> sql) {
        InvocationHandler handler = (proxy, method, args) -> {
            try {
                if ("getConnection".equals(method.getName())) {
                    Connection connection = (Connection) method.invoke(inner, args);
                    return recordingConnection(connection, sql);
                }
                return method.invoke(inner, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        };
        return (DataSource)
                Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, handler);
    }

    private static Connection recordingConnection(Connection inner, List<String> sql) {
        InvocationHandler handler = (proxy, method, args) -> {
            try {
                if ("prepareStatement".equals(method.getName()) && args != null && args[0] instanceof String text) {
                    sql.add(text);
                }
                Object result = method.invoke(inner, args);
                if (result == inner) {
                    return proxy;
                }
                return result;
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        };
        return (Connection)
                Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    private static List<String> postWriteSql(List<String> sql) {
        return sql.stream().filter(ObjectCardinalityTest::isPostWriteSql).toList();
    }

    private static boolean isPostWriteSql(String sql) {
        return isLockSql(sql) || isIncomingSql(sql) || isSubjectClassSql(sql) || isOpenLinksSql(sql);
    }

    private static boolean isLockSql(String sql) {
        return normalize(sql).contains("pg_advisory_xact_lock");
    }

    private static boolean isIncomingSql(String sql) {
        String n = normalize(sql);
        return n.contains("object_iri = any") && n.contains("from links");
    }

    private static boolean isSubjectClassSql(String sql) {
        String n = normalize(sql);
        return n.contains("select iri, class_iri from instances") && n.contains("iri = any");
    }

    private static boolean isOpenLinksSql(String sql) {
        String n = normalize(sql);
        return n.contains("from links") && n.contains("left join") && n.contains("instances");
    }

    private static String normalize(String sql) {
        return sql.replaceAll("\\s+", " ").toLowerCase();
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static final class RulesBuilder {
        private final Set<String> classes = new LinkedHashSet<>();
        private final Set<String> objectProperties = new LinkedHashSet<>();
        private final Set<String> dataProperties = new LinkedHashSet<>();
        private final Map<String, Set<String>> parentsByChild = new HashMap<>();
        private final Map<String, Set<String>> domains = new HashMap<>();
        private final Map<String, List<PropertyRange>> ranges = new HashMap<>();
        private final List<ClassRestriction> restrictions = new ArrayList<>();
        private final List<FunctionalProperty> functional = new ArrayList<>();
        private final List<EnumerationRow> enumerations = new ArrayList<>();

        RulesBuilder cls(String... iris) {
            classes.addAll(List.of(iris));
            return this;
        }

        RulesBuilder data(String... iris) {
            dataProperties.addAll(List.of(iris));
            return this;
        }

        RulesBuilder obj(String... iris) {
            objectProperties.addAll(List.of(iris));
            return this;
        }

        RulesBuilder parent(String child, String parent) {
            parentsByChild.computeIfAbsent(child, key -> new LinkedHashSet<>()).add(parent);
            return this;
        }

        RulesBuilder domain(String propertyIri, String classIri) {
            domains.computeIfAbsent(propertyIri, key -> new LinkedHashSet<>()).add(classIri);
            return this;
        }

        RulesBuilder range(String propertyIri, String datatypeIri) {
            ranges.computeIfAbsent(propertyIri, key -> new ArrayList<>())
                    .add(new PropertyRange(datatypeIri, RangeKind.DATATYPE));
            return this;
        }

        RulesBuilder classRange(String propertyIri, String classIri) {
            ranges.computeIfAbsent(propertyIri, key -> new ArrayList<>())
                    .add(new PropertyRange(classIri, RangeKind.CLASS));
            return this;
        }

        RulesBuilder min(String classIri, String propertyIri, int min) {
            restrictions.add(
                    new ClassRestriction(classIri, propertyIri, PropertyKind.OBJECT_PROPERTY, min, null, null));
            return this;
        }

        RulesBuilder max(String classIri, String propertyIri, int max) {
            restrictions.add(
                    new ClassRestriction(classIri, propertyIri, PropertyKind.OBJECT_PROPERTY, null, max, null));
            return this;
        }

        RulesBuilder functionalObject(String propertyIri) {
            functional.add(new FunctionalProperty(propertyIri, PropertyKind.OBJECT_PROPERTY));
            return this;
        }

        ValidationRules build() {
            return ValidationRules.forTest(
                    classes,
                    objectProperties,
                    dataProperties,
                    parentsByChild,
                    domains,
                    ranges,
                    restrictions,
                    functional,
                    enumerations);
        }
    }
}
