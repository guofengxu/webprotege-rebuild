package wprebuild.instances.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import wprebuild.instances.rules.EnumerationMember.MemberKind;

@Testcontainers
class ConstraintRulesLoadTest {

    private static final String NS = "http://example.org/p9#";
    private static final String ANIMAL = NS + "Animal";
    private static final String MAMMAL = NS + "Mammal";
    private static final String DOG = NS + "Dog";
    private static final String CAT = NS + "Cat";
    private static final String WILD = NS + "Wild";
    private static final String WOLF = NS + "Wolf";
    private static final String COLOR = NS + "Color";
    private static final String STATUS = NS + "Status";
    private static final String HAS_NAME = NS + "hasName";
    private static final String HAS_PARENT = NS + "hasParent";
    private static final String HAS_AGE = NS + "hasAge";
    private static final String HAS_OWNER = NS + "hasOwner";
    private static final String OTHER_PROP = NS + "otherProp";
    private static final String RED = NS + "Red";
    private static final String GREEN = NS + "Green";
    private static final String BLUE = NS + "Blue";
    private static final String YELLOW = NS + "Yellow";
    private static final String XSD_STRING = "http://www.w3.org/2001/XMLSchema#string";
    private static final String XSD_INTEGER = "http://www.w3.org/2001/XMLSchema#integer";
    private static final UUID PROJECT_A = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    private static final UUID PROJECT_B = UUID.fromString("bbbbbbbb-cccc-dddd-eeee-ffffffffffff");
    private static final long REV_NO = 7L;

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    private static DataSource projectionDs;
    private static ValidationRules rulesA;
    private static ValidationRules rulesB;

    @BeforeAll
    static void createDatabase() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("create database wp_projection_constraints");
        }
        projectionDs = dataSource("wp_projection_constraints");
        applyProjectionSchema(projectionDs);
        seedProjection(projectionDs);
        rulesA = new ProjectionRuleSource(projectionDs).load(PROJECT_A);
        rulesB = new ProjectionRuleSource(projectionDs).load(PROJECT_B);
    }

    @Test
    void load_reads_restrictions_functional_properties_and_enumerations() {
        assertThat(rulesA.ontologyRev()).isEqualTo(REV_NO);
        assertThat(rulesA.isFunctional(HAS_AGE)).isTrue();
        assertThat(rulesA.isFunctional(HAS_OWNER)).isTrue();
        assertThat(rulesA.isFunctional(HAS_NAME)).isFalse();
        assertThat(rulesA.hasObjectCardinalityRules()).isTrue();
        assertThat(rulesA.hasQualifiedObjectRestrictions()).isTrue();
    }

    @Test
    void subclass_inherits_parent_restrictions_and_exactly_row_is_preserved() {
        ClassRestriction animalName = new ClassRestriction(ANIMAL, HAS_NAME, PropertyKind.DATA_PROPERTY, 1, null, null);
        ClassRestriction mammalParent =
                new ClassRestriction(MAMMAL, HAS_PARENT, PropertyKind.OBJECT_PROPERTY, 1, 2, ANIMAL);
        ClassRestriction dogExactly = new ClassRestriction(DOG, HAS_NAME, PropertyKind.DATA_PROPERTY, 1, 1, null);

        assertThat(rulesA.restrictionsFor(DOG)).containsExactly(animalName, dogExactly, mammalParent);
        assertThat(dogExactly.minCount()).isEqualTo(1);
        assertThat(dogExactly.maxCount()).isEqualTo(1);
        assertThat(rulesA.restrictionsFor(CAT)).containsExactly(animalName, mammalParent);
        assertThat(rulesA.restrictionsFor(WILD)).containsExactly(animalName);
    }

    @Test
    void enumerations_group_by_enumeration_no_and_do_not_mix_owner_kinds() {
        List<Set<EnumerationMember>> colorEnums = rulesA.enumerations(OwnerKind.CLASS, COLOR);
        assertThat(colorEnums).hasSize(2);
        assertThat(colorEnums.get(0))
                .containsExactlyInAnyOrder(
                        new EnumerationMember(MemberKind.INDIVIDUAL, RED, null),
                        new EnumerationMember(MemberKind.INDIVIDUAL, GREEN, null));
        assertThat(colorEnums.get(1)).containsExactly(new EnumerationMember(MemberKind.INDIVIDUAL, BLUE, null));

        List<Set<EnumerationMember>> statusAsProperty = rulesA.enumerations(OwnerKind.DATA_PROPERTY, STATUS);
        List<Set<EnumerationMember>> statusAsDatatype = rulesA.enumerations(OwnerKind.DATATYPE, STATUS);
        assertThat(statusAsProperty).hasSize(1);
        assertThat(statusAsProperty.get(0))
                .containsExactlyInAnyOrder(
                        new EnumerationMember(MemberKind.LITERAL, "open", XSD_STRING),
                        new EnumerationMember(MemberKind.LITERAL, "closed", XSD_STRING));
        assertThat(statusAsDatatype).hasSize(1);
        assertThat(statusAsDatatype.get(0))
                .containsExactly(new EnumerationMember(MemberKind.LITERAL, "1", XSD_INTEGER));
        assertThat(statusAsProperty.get(0)).doesNotContainAnyElementsOf(statusAsDatatype.get(0));

        assertThat(rulesA.enumerations(OwnerKind.CLASS, ANIMAL)).isEmpty();
    }

    @Test
    void object_cardinality_flags_are_false_without_object_property_rules() {
        assertThat(rulesB.hasObjectCardinalityRules()).isFalse();
        assertThat(rulesB.hasQualifiedObjectRestrictions()).isFalse();
        assertThat(rulesB.isFunctional(OTHER_PROP)).isTrue();
        assertThat(rulesB.restrictionsFor(ANIMAL))
                .containsExactly(
                        new ClassRestriction(ANIMAL, OTHER_PROP, PropertyKind.DATA_PROPERTY, 1, null, XSD_STRING));
    }

    @Test
    void descendant_closure_includes_self_multiple_levels_and_multiple_parents() {
        assertThat(rulesA.descendantClosure(ANIMAL)).containsExactlyInAnyOrder(ANIMAL, MAMMAL, DOG, CAT, WILD, WOLF);
        assertThat(rulesA.descendantClosure(MAMMAL)).containsExactlyInAnyOrder(MAMMAL, DOG, CAT, WOLF);
        assertThat(rulesA.descendantClosure(DOG)).containsExactlyInAnyOrder(DOG, WOLF);
        assertThat(rulesA.descendantClosure(WILD)).containsExactlyInAnyOrder(WILD, WOLF);
        assertThat(rulesA.descendantClosure(WOLF)).containsExactly(WOLF);
    }

    @Test
    void rows_from_another_project_are_not_loaded() {
        assertThat(rulesA.restrictionsFor(ANIMAL))
                .extracting(ClassRestriction::propertyIri)
                .containsExactly(HAS_NAME)
                .doesNotContain(OTHER_PROP);
        assertThat(rulesA.isFunctional(OTHER_PROP)).isFalse();
        assertThat(rulesA.enumerations(OwnerKind.CLASS, COLOR))
                .allSatisfy(members -> assertThat(members)
                        .extracting(EnumerationMember::member)
                        .doesNotContain(YELLOW));
        assertThat(rulesB.enumerations(OwnerKind.CLASS, COLOR))
                .containsExactly(Set.of(new EnumerationMember(MemberKind.INDIVIDUAL, YELLOW, null)));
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
            seedProjectState(statement, PROJECT_A, now);
            seedProjectState(statement, PROJECT_B, now);
            seedEntitiesAndHierarchy(statement);
            seedConstraints(statement);
        }
    }

    private static void seedProjectState(Statement statement, UUID projectId, Timestamp now) throws Exception {
        statement.execute("""
                insert into projection.project_state
                    (project_id, rev_no, rebuilt_at, updated_at, contract_version)
                values ('%s', %d, '%s', '%s', %d)
                """.formatted(projectId, REV_NO, now, now, ProjectionContract.EXPECTED_VERSION));
    }

    private static void seedEntitiesAndHierarchy(Statement statement) throws Exception {
        statement.execute("""
                insert into projection.entities (project_id, iri, entity_type, deprecated) values
                ('%s', '%s', 'CLASS', false),
                ('%s', '%s', 'CLASS', false),
                ('%s', '%s', 'CLASS', false),
                ('%s', '%s', 'CLASS', false),
                ('%s', '%s', 'CLASS', false),
                ('%s', '%s', 'CLASS', false),
                ('%s', '%s', 'DATA_PROPERTY', false),
                ('%s', '%s', 'DATA_PROPERTY', false),
                ('%s', '%s', 'OBJECT_PROPERTY', false),
                ('%s', '%s', 'OBJECT_PROPERTY', false),
                ('%s', '%s', 'CLASS', false),
                ('%s', '%s', 'DATA_PROPERTY', false)
                """.formatted(
                        PROJECT_A,
                        ANIMAL,
                        PROJECT_A,
                        MAMMAL,
                        PROJECT_A,
                        DOG,
                        PROJECT_A,
                        CAT,
                        PROJECT_A,
                        WILD,
                        PROJECT_A,
                        WOLF,
                        PROJECT_A,
                        HAS_NAME,
                        PROJECT_A,
                        HAS_AGE,
                        PROJECT_A,
                        HAS_PARENT,
                        PROJECT_A,
                        HAS_OWNER,
                        PROJECT_B,
                        ANIMAL,
                        PROJECT_B,
                        OTHER_PROP));

        statement.execute("""
                insert into projection.hierarchy_edges (project_id, hierarchy, child_iri, parent_iri) values
                ('%s', 'CLASS', '%s', '%s'),
                ('%s', 'CLASS', '%s', '%s'),
                ('%s', 'CLASS', '%s', '%s'),
                ('%s', 'CLASS', '%s', '%s'),
                ('%s', 'CLASS', '%s', '%s'),
                ('%s', 'CLASS', '%s', '%s')
                """.formatted(
                        PROJECT_A, MAMMAL, ANIMAL, PROJECT_A, DOG, MAMMAL, PROJECT_A, CAT, MAMMAL, PROJECT_A, WILD,
                        ANIMAL, PROJECT_A, WOLF, DOG, PROJECT_A, WOLF, WILD));
    }

    private static void seedConstraints(Statement statement) throws Exception {
        statement.execute("""
                insert into projection.class_restrictions
                    (project_id, class_iri, property_iri, property_kind, min_count, max_count, filler_iri)
                values
                ('%s', '%s', '%s', 'DATA_PROPERTY', 1, null, null),
                ('%s', '%s', '%s', 'OBJECT_PROPERTY', 1, 2, '%s'),
                ('%s', '%s', '%s', 'DATA_PROPERTY', 1, 1, null),
                ('%s', '%s', '%s', 'DATA_PROPERTY', 1, null, '%s')
                """.formatted(
                        PROJECT_A,
                        ANIMAL,
                        HAS_NAME,
                        PROJECT_A,
                        MAMMAL,
                        HAS_PARENT,
                        ANIMAL,
                        PROJECT_A,
                        DOG,
                        HAS_NAME,
                        PROJECT_B,
                        ANIMAL,
                        OTHER_PROP,
                        XSD_STRING));

        statement.execute("""
                insert into projection.functional_properties (project_id, property_iri, property_kind) values
                ('%s', '%s', 'DATA_PROPERTY'),
                ('%s', '%s', 'OBJECT_PROPERTY'),
                ('%s', '%s', 'DATA_PROPERTY')
                """.formatted(PROJECT_A, HAS_AGE, PROJECT_A, HAS_OWNER, PROJECT_B, OTHER_PROP));

        statement.execute("""
                insert into projection.enumeration_members
                    (project_id, owner_iri, owner_kind, enumeration_no, member_kind, member, datatype_iri)
                values
                ('%s', '%s', 'CLASS', 1, 'INDIVIDUAL', '%s', null),
                ('%s', '%s', 'CLASS', 1, 'INDIVIDUAL', '%s', null),
                ('%s', '%s', 'CLASS', 2, 'INDIVIDUAL', '%s', null),
                ('%s', '%s', 'DATA_PROPERTY', 1, 'LITERAL', 'open', '%s'),
                ('%s', '%s', 'DATA_PROPERTY', 1, 'LITERAL', 'closed', '%s'),
                ('%s', '%s', 'DATATYPE', 1, 'LITERAL', '1', '%s'),
                ('%s', '%s', 'CLASS', 1, 'INDIVIDUAL', '%s', null)
                """.formatted(
                        PROJECT_A,
                        COLOR,
                        RED,
                        PROJECT_A,
                        COLOR,
                        GREEN,
                        PROJECT_A,
                        COLOR,
                        BLUE,
                        PROJECT_A,
                        STATUS,
                        XSD_STRING,
                        PROJECT_A,
                        STATUS,
                        XSD_STRING,
                        PROJECT_A,
                        STATUS,
                        XSD_INTEGER,
                        PROJECT_B,
                        COLOR,
                        YELLOW));
    }
}
