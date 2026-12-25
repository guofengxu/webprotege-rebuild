package wprebuild.instances.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import wprebuild.instances.InstanceRecord;
import wprebuild.instances.LinkRecord;
import wprebuild.instances.rules.AttributesJson.AttributeValue;
import wprebuild.instances.rules.AttributesJson.ValueKind;
import wprebuild.instances.rules.ConstraintRules.EnumerationRow;
import wprebuild.instances.rules.ConstraintRules.FunctionalProperty;
import wprebuild.instances.rules.EnumerationMember.MemberKind;
import wprebuild.instances.rules.PropertyRange.RangeKind;

class InstanceConstraintValidationTest {

    private static final String NS = "http://example.org/p9-04#";
    private static final String ANIMAL = NS + "Animal";
    private static final String DOG = NS + "Dog";
    private static final String COLOR = NS + "Color";
    private static final String PRIMARY_COLOR = NS + "PrimaryColor";
    private static final String HAS_NAME = NS + "hasName";
    private static final String HAS_AGE = NS + "hasAge";
    private static final String HAS_SCORE = NS + "hasScore";
    private static final String HAS_FLAG = NS + "hasFlag";
    private static final String STATUS = NS + "status";
    private static final String HAS_COLOR = NS + "hasColor";
    private static final String CODE = NS + "code";
    private static final String RED = NS + "Red";
    private static final String GREEN = NS + "Green";
    private static final String BLUE = NS + "Blue";
    private static final String OTHER = NS + "Other";
    private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
    private static final String XSD_STRING = XSD + "string";
    private static final String XSD_INTEGER = XSD + "integer";
    private static final String XSD_DECIMAL = XSD + "decimal";
    private static final String XSD_BOOLEAN = XSD + "boolean";
    private static final String XSD_INT = XSD + "int";
    private static final String XSD_DOUBLE = XSD + "double";
    private static final String ENUM_INT = NS + "EnumInt";

    private final InstanceValidator validator = new InstanceValidator();

    @Test
    void parseValues_maps_null_scalar_and_array_elements() {
        Map<String, List<AttributeValue>> parsed = AttributesJson.parseValues("{\"" + HAS_NAME + "\": null, \""
                + HAS_AGE + "\": 2, \"" + STATUS + "\": [\"open\", 1, true, null, [], {}]}");

        assertThat(parsed.get(HAS_NAME)).isEmpty();
        assertThat(parsed.get(HAS_AGE)).containsExactly(new AttributeValue(ValueKind.INTEGER, "2"));
        assertThat(parsed.get(STATUS))
                .containsExactly(
                        new AttributeValue(ValueKind.STRING, "open"),
                        new AttributeValue(ValueKind.INTEGER, "1"),
                        new AttributeValue(ValueKind.BOOLEAN, "true"),
                        new AttributeValue(ValueKind.NULL, ""),
                        new AttributeValue(ValueKind.ARRAY, ""),
                        new AttributeValue(ValueKind.OBJECT, ""));
    }

    @Test
    void required_missing_null_and_empty_array_are_zero_values() {
        ValidationRules rules = rules(b -> {
            b.cls(ANIMAL).data(HAS_NAME).range(HAS_NAME, XSD_STRING);
            b.min(ANIMAL, HAS_NAME, 1);
        });

        assertMin(validator.validate(record(NS + "a1", ANIMAL, "{}"), rules), HAS_NAME, 1, 0);
        assertMin(validator.validate(record(NS + "a2", ANIMAL, obj(HAS_NAME, "null")), rules), HAS_NAME, 1, 0);
        assertMin(validator.validate(record(NS + "a3", ANIMAL, obj(HAS_NAME, "[]")), rules), HAS_NAME, 1, 0);
        assertThat(validator.validate(record(NS + "a4", ANIMAL, obj(HAS_NAME, "\"Rex\"")), rules))
                .isEmpty();
    }

    @Test
    void subclass_inherits_parent_min_cardinality() {
        ValidationRules rules = rules(b -> {
            b.cls(ANIMAL, DOG).parent(DOG, ANIMAL).data(HAS_NAME).range(HAS_NAME, XSD_STRING);
            b.min(ANIMAL, HAS_NAME, 1);
        });

        assertMin(validator.validate(record(NS + "d1", DOG, "{}"), rules), HAS_NAME, 1, 0);
        assertThat(validator.validate(record(NS + "d2", DOG, obj(HAS_NAME, "\"Rex\"")), rules))
                .isEmpty();
    }

    @Test
    void exact_cardinality_two_accepts_two_values_only() {
        ValidationRules rules = rules(b -> {
            b.cls(ANIMAL).data(HAS_NAME).range(HAS_NAME, XSD_STRING);
            b.exact(ANIMAL, HAS_NAME, 2);
        });

        assertMin(validator.validate(record(NS + "a1", ANIMAL, obj(HAS_NAME, "\"a\"")), rules), HAS_NAME, 2, 1);
        assertThat(validator.validate(record(NS + "a2", ANIMAL, obj(HAS_NAME, "[\"a\", \"b\"]")), rules))
                .isEmpty();
        assertMax(
                validator.validate(record(NS + "a3", ANIMAL, obj(HAS_NAME, "[\"a\", \"b\", \"c\"]")), rules),
                HAS_NAME,
                2,
                3);
    }

    @Test
    void qualified_filler_counts_only_matching_datatype_values() {
        ValidationRules rules = rules(b -> {
            b.cls(ANIMAL).data(HAS_NAME);
            b.restriction(ANIMAL, HAS_NAME, 1, null, XSD_STRING);
        });

        assertMin(validator.validate(record(NS + "a1", ANIMAL, obj(HAS_NAME, "[1, true]")), rules), HAS_NAME, 1, 0);
        assertThat(validator.validate(record(NS + "a2", ANIMAL, obj(HAS_NAME, "[1, \"Rex\"]")), rules))
                .isEmpty();
    }

    @Test
    void contradictory_min_and_max_both_reported() {
        ValidationRules rules = rules(b -> {
            b.cls(ANIMAL).data(HAS_NAME).range(HAS_NAME, XSD_STRING);
            b.restriction(ANIMAL, HAS_NAME, 3, 1, null);
        });

        List<Violation> violations =
                validator.validate(record(NS + "a1", ANIMAL, obj(HAS_NAME, "[\"a\", \"b\"]")), rules);
        assertMin(violations, HAS_NAME, 3, 2);
        assertMax(violations, HAS_NAME, 1, 2);
    }

    @Test
    void functional_data_property_rejects_two_array_elements() {
        ValidationRules rules = rules(b -> {
            b.cls(ANIMAL).data(HAS_AGE).range(HAS_AGE, XSD_INTEGER);
            b.functionalData(HAS_AGE);
        });

        assertMax(validator.validate(record(NS + "a1", ANIMAL, obj(HAS_AGE, "[1, 2]")), rules), HAS_AGE, 1, 2);
        assertThat(validator.validate(record(NS + "a2", ANIMAL, obj(HAS_AGE, "4")), rules))
                .isEmpty();
    }

    @Test
    void data_property_enumeration_requires_every_group() {
        ValidationRules rules = rules(b -> {
            b.cls(ANIMAL).data(STATUS).range(STATUS, XSD_STRING);
            b.dataEnum(STATUS, 1, "open", XSD_STRING);
            b.dataEnum(STATUS, 1, "closed", XSD_STRING);
            b.dataEnum(STATUS, 1, "held", XSD_STRING);
            b.dataEnum(STATUS, 2, "open", XSD_STRING);
            b.dataEnum(STATUS, 2, "held", XSD_STRING);
        });

        assertThat(validator.validate(record(NS + "a1", ANIMAL, obj(STATUS, "\"open\"")), rules))
                .isEmpty();
        assertNotInEnumeration(
                validator.validate(record(NS + "a2", ANIMAL, obj(STATUS, "\"closed\"")), rules), STATUS, "closed");
        assertNotInEnumeration(
                validator.validate(record(NS + "a3", ANIMAL, obj(STATUS, "[\"open\", \"nope\"]")), rules),
                STATUS,
                "nope");
    }

    @Test
    void datatype_definition_enumeration_and_intersection_with_property_enum() {
        ValidationRules rules = rules(b -> {
            b.cls(ANIMAL).data(HAS_SCORE).range(HAS_SCORE, ENUM_INT);
            b.datatypeEnum(ENUM_INT, 1, "1", XSD_INTEGER);
            b.datatypeEnum(ENUM_INT, 1, "2", XSD_INTEGER);
            b.dataEnum(HAS_SCORE, 1, "2", XSD_INTEGER);
            b.dataEnum(HAS_SCORE, 1, "3", XSD_INTEGER);
        });

        assertThat(validator.validate(record(NS + "a1", ANIMAL, obj(HAS_SCORE, "2")), rules))
                .isEmpty();
        assertNotInEnumeration(
                validator.validate(record(NS + "a2", ANIMAL, obj(HAS_SCORE, "1")), rules), HAS_SCORE, "1");
    }

    @Test
    void literal_comparison_string_numeric_and_boolean() {
        ValidationRules decimalRules = rules(b -> {
            b.cls(ANIMAL).data(HAS_SCORE).range(HAS_SCORE, XSD_DECIMAL);
            b.dataEnum(HAS_SCORE, 1, "1.0", XSD_DECIMAL);
        });
        assertThat(validator.validate(record(NS + "n1", ANIMAL, obj(HAS_SCORE, "1")), decimalRules))
                .isEmpty();
        assertThat(validator.validate(record(NS + "n2", ANIMAL, obj(HAS_SCORE, "1.0")), decimalRules))
                .isEmpty();
        assertNotInEnumeration(
                validator.validate(record(NS + "n3", ANIMAL, obj(HAS_SCORE, "\"1\"")), decimalRules), HAS_SCORE, "1");

        ValidationRules stringRules = rules(b -> {
            b.cls(ANIMAL).data(HAS_NAME).range(HAS_NAME, XSD_STRING);
            b.dataEnum(HAS_NAME, 1, "Rex", XSD_STRING);
        });
        assertThat(validator.validate(record(NS + "s1", ANIMAL, obj(HAS_NAME, "\"Rex\"")), stringRules))
                .isEmpty();
        assertNotInEnumeration(
                validator.validate(record(NS + "s2", ANIMAL, obj(HAS_NAME, "\"rex\"")), stringRules), HAS_NAME, "rex");

        ValidationRules booleanRules = rules(b -> {
            b.cls(ANIMAL).data(HAS_FLAG).range(HAS_FLAG, XSD_BOOLEAN);
            b.dataEnum(HAS_FLAG, 1, "1", XSD_BOOLEAN);
            b.dataEnum(HAS_FLAG, 1, "false", XSD_BOOLEAN);
        });
        assertThat(validator.validate(record(NS + "b1", ANIMAL, obj(HAS_FLAG, "true")), booleanRules))
                .isEmpty();
        assertThat(validator.validate(record(NS + "b2", ANIMAL, obj(HAS_FLAG, "false")), booleanRules))
                .isEmpty();
    }

    @Test
    void link_object_must_belong_to_every_enumeration_class() {
        ValidationRules rules = rules(b -> {
            b.cls(ANIMAL, COLOR, PRIMARY_COLOR).parent(PRIMARY_COLOR, COLOR);
            b.obj(HAS_COLOR).classRange(HAS_COLOR, COLOR);
            b.classEnum(COLOR, 1, RED);
            b.classEnum(COLOR, 1, GREEN);
        });

        assertThat(validator.validateLink(new LinkRecord(NS + "a1", HAS_COLOR, RED), ANIMAL, COLOR, rules))
                .isEmpty();
        assertNotInEnumeration(
                validator.validateLink(new LinkRecord(NS + "a1", HAS_COLOR, BLUE), ANIMAL, COLOR, rules),
                HAS_COLOR,
                BLUE);
        assertThat(validator.validateLink(new LinkRecord(NS + "a1", HAS_COLOR, RED), ANIMAL, PRIMARY_COLOR, rules))
                .isEmpty();
        assertNotInEnumeration(
                validator.validateLink(new LinkRecord(NS + "a1", HAS_COLOR, BLUE), ANIMAL, PRIMARY_COLOR, rules),
                HAS_COLOR,
                BLUE);
    }

    @Test
    void upsert_rejects_new_members_of_enumerated_class() {
        ValidationRules rules = rules(b -> {
            b.cls(COLOR, PRIMARY_COLOR).parent(PRIMARY_COLOR, COLOR);
            b.classEnum(COLOR, 1, RED);
            b.classEnum(COLOR, 1, GREEN);
        });

        assertThat(validator.validate(record(RED, COLOR, "{}"), rules)).isEmpty();
        List<Violation> rejected = validator.validate(record(OTHER, COLOR, "{}"), rules);
        assertThat(rejected).anySatisfy(v -> {
            assertThat(v.code()).isEqualTo("NOT_IN_ENUMERATION");
            assertThat(v.propertyIri()).isEmpty();
            assertThat(v.message()).contains(OTHER);
        });
        assertThat(validator.validate(record(RED, PRIMARY_COLOR, "{}"), rules)).isEmpty();
        assertThat(validator.validate(record(OTHER, PRIMARY_COLOR, "{}"), rules))
                .anySatisfy(v -> assertThat(v.code()).isEqualTo("NOT_IN_ENUMERATION"));
    }

    @Test
    void numeric_family_and_enumerated_datatype_replace_kind_check() {
        ValidationRules intRules = rules(b -> b.cls(ANIMAL).data(HAS_AGE).range(HAS_AGE, XSD_INT));
        assertThat(validator.validate(record(NS + "i1", ANIMAL, obj(HAS_AGE, "5")), intRules))
                .isEmpty();
        assertThat(validator.validate(record(NS + "i2", ANIMAL, obj(HAS_AGE, "\"5\"")), intRules))
                .anySatisfy(v -> {
                    assertThat(v.code()).isEqualTo("DATATYPE_MISMATCH");
                    assertThat(v.propertyIri()).isEqualTo(HAS_AGE);
                });

        ValidationRules doubleRules = rules(b -> b.cls(ANIMAL).data(HAS_SCORE).range(HAS_SCORE, XSD_DOUBLE));
        assertThat(validator.validate(record(NS + "d1", ANIMAL, obj(HAS_SCORE, "1.5")), doubleRules))
                .isEmpty();
        assertThat(validator.validate(record(NS + "d2", ANIMAL, obj(HAS_SCORE, "2")), doubleRules))
                .isEmpty();

        ValidationRules enumerated = rules(b -> {
            b.cls(ANIMAL).data(HAS_SCORE).range(HAS_SCORE, ENUM_INT);
            b.datatypeEnum(ENUM_INT, 1, "1", XSD_INTEGER);
            b.datatypeEnum(ENUM_INT, 1, "2", XSD_INTEGER);
        });
        assertThat(validator.validate(record(NS + "e1", ANIMAL, obj(HAS_SCORE, "1")), enumerated))
                .isEmpty();
        List<Violation> notInEnum = validator.validate(record(NS + "e2", ANIMAL, obj(HAS_SCORE, "3")), enumerated);
        assertThat(notInEnum).extracting(Violation::code).containsExactly("NOT_IN_ENUMERATION");
        assertThat(notInEnum).noneMatch(v -> v.code().equals("DATATYPE_MISMATCH"));
    }

    @Test
    void top_level_null_is_zero_values_not_datatype_mismatch() {
        ValidationRules rules = rules(b -> {
            b.cls(ANIMAL).data(HAS_NAME).range(HAS_NAME, XSD_STRING);
            b.min(ANIMAL, HAS_NAME, 1);
        });

        List<Violation> violations = validator.validate(record(NS + "a1", ANIMAL, obj(HAS_NAME, "null")), rules);
        assertThat(violations).noneMatch(v -> v.code().equals("DATATYPE_MISMATCH"));
        assertMin(violations, HAS_NAME, 1, 0);
    }

    @Test
    void array_elements_are_checked_individually_and_composites_always_mismatch() {
        ValidationRules withRange = rules(b -> b.cls(ANIMAL).data(HAS_NAME).range(HAS_NAME, XSD_STRING));
        List<Violation> mixed = validator.validate(record(NS + "a1", ANIMAL, obj(HAS_NAME, "[\"a\", 1]")), withRange);
        assertThat(mixed).hasSize(1);
        assertThat(mixed.get(0).code()).isEqualTo("DATATYPE_MISMATCH");
        assertThat(mixed.get(0).propertyIri()).isEqualTo(HAS_NAME);

        ValidationRules noRange = rules(b -> b.cls(ANIMAL).data(CODE));
        assertThat(validator.validate(record(NS + "a2", ANIMAL, obj(CODE, "[{}]")), noRange))
                .anySatisfy(v -> {
                    assertThat(v.code()).isEqualTo("DATATYPE_MISMATCH");
                    assertThat(v.propertyIri()).isEqualTo(CODE);
                });
        assertThat(validator.validate(record(NS + "a3", ANIMAL, obj(HAS_NAME, "[\"a\", \"b\"]")), withRange))
                .isEmpty();
    }

    private static void assertMin(List<Violation> violations, String propertyIri, int min, int actual) {
        assertThat(violations).anySatisfy(v -> {
            assertThat(v.code()).isEqualTo("MIN_CARDINALITY");
            assertThat(v.propertyIri()).isEqualTo(propertyIri);
            assertThat(v.message()).contains(propertyIri, "min " + min, String.valueOf(actual));
        });
    }

    private static void assertMax(List<Violation> violations, String propertyIri, int max, int actual) {
        assertThat(violations).anySatisfy(v -> {
            assertThat(v.code()).isEqualTo("MAX_CARDINALITY");
            assertThat(v.propertyIri()).isEqualTo(propertyIri);
            assertThat(v.message()).contains(propertyIri, "max " + max, String.valueOf(actual));
        });
    }

    private static void assertNotInEnumeration(List<Violation> violations, String propertyIri, String value) {
        assertThat(violations).anySatisfy(v -> {
            assertThat(v.code()).isEqualTo("NOT_IN_ENUMERATION");
            assertThat(v.propertyIri()).isEqualTo(propertyIri);
            assertThat(v.message()).contains(value);
        });
    }

    private static InstanceRecord record(String iri, String classIri, String attributesJson) {
        return new InstanceRecord(iri, classIri, attributesJson, "test", 0L);
    }

    private static String obj(String propertyIri, String rawValue) {
        return "{\"" + propertyIri + "\": " + rawValue + "}";
    }

    private static ValidationRules rules(Consumer<RulesBuilder> spec) {
        RulesBuilder builder = new RulesBuilder();
        spec.accept(builder);
        return builder.build();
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
            return restriction(classIri, propertyIri, min, null, null);
        }

        RulesBuilder exact(String classIri, String propertyIri, int count) {
            return restriction(classIri, propertyIri, count, count, null);
        }

        RulesBuilder restriction(String classIri, String propertyIri, Integer min, Integer max, String fillerIri) {
            restrictions.add(
                    new ClassRestriction(classIri, propertyIri, PropertyKind.DATA_PROPERTY, min, max, fillerIri));
            return this;
        }

        RulesBuilder functionalData(String propertyIri) {
            functional.add(new FunctionalProperty(propertyIri, PropertyKind.DATA_PROPERTY));
            return this;
        }

        RulesBuilder dataEnum(String ownerIri, int enumerationNo, String lexical, String datatypeIri) {
            enumerations.add(new EnumerationRow(
                    OwnerKind.DATA_PROPERTY,
                    ownerIri,
                    enumerationNo,
                    new EnumerationMember(MemberKind.LITERAL, lexical, datatypeIri)));
            return this;
        }

        RulesBuilder datatypeEnum(String ownerIri, int enumerationNo, String lexical, String datatypeIri) {
            enumerations.add(new EnumerationRow(
                    OwnerKind.DATATYPE,
                    ownerIri,
                    enumerationNo,
                    new EnumerationMember(MemberKind.LITERAL, lexical, datatypeIri)));
            return this;
        }

        RulesBuilder classEnum(String ownerIri, int enumerationNo, String individualIri) {
            enumerations.add(new EnumerationRow(
                    OwnerKind.CLASS,
                    ownerIri,
                    enumerationNo,
                    new EnumerationMember(MemberKind.INDIVIDUAL, individualIri, null)));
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
