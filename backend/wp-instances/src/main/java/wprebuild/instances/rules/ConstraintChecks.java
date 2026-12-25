package wprebuild.instances.rules;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import wprebuild.instances.LinkRecord;
import wprebuild.instances.rules.AttributesJson.AttributeValue;
import wprebuild.instances.rules.AttributesJson.ValueKind;
import wprebuild.instances.rules.EnumerationMember.MemberKind;
import wprebuild.instances.rules.PropertyRange.RangeKind;

/** Cardinality, functional-data and enumeration checks (ADR-016 §5). */
final class ConstraintChecks {

    private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
    private static final String XSD_STRING = XSD + "string";
    private static final String XSD_INTEGER = XSD + "integer";
    private static final String XSD_DECIMAL = XSD + "decimal";
    private static final String XSD_BOOLEAN = XSD + "boolean";
    private static final String XSD_DATE_TIME = XSD + "dateTime";
    private static final Set<String> INTEGER_DATATYPES = Set.of(
            XSD_INTEGER,
            XSD + "int",
            XSD + "long",
            XSD + "short",
            XSD + "byte",
            XSD + "nonNegativeInteger",
            XSD + "positiveInteger",
            XSD + "nonPositiveInteger",
            XSD + "negativeInteger",
            XSD + "unsignedInt",
            XSD + "unsignedLong");
    private static final Set<String> FLOAT_DATATYPES = Set.of(XSD + "double", XSD + "float");

    private ConstraintChecks() {}

    static boolean matchesDatatype(String datatypeIri, ValueKind kind) {
        if (INTEGER_DATATYPES.contains(datatypeIri)) {
            return kind == ValueKind.INTEGER;
        }
        if (XSD_DECIMAL.equals(datatypeIri)) {
            return kind == ValueKind.INTEGER || kind == ValueKind.DECIMAL;
        }
        if (FLOAT_DATATYPES.contains(datatypeIri)) {
            return kind == ValueKind.INTEGER || kind == ValueKind.DECIMAL;
        }
        if (XSD_BOOLEAN.equals(datatypeIri)) {
            return kind == ValueKind.BOOLEAN;
        }
        if (XSD_STRING.equals(datatypeIri) || XSD_DATE_TIME.equals(datatypeIri)) {
            return kind == ValueKind.STRING;
        }
        return kind == ValueKind.STRING;
    }

    static void checkAttributeValues(
            String subjectIri,
            String classIri,
            Map<String, List<AttributeValue>> attributes,
            ValidationRules rules,
            List<Violation> violations) {
        for (Map.Entry<String, List<AttributeValue>> entry : attributes.entrySet()) {
            String propertyIri = entry.getKey();
            List<AttributeValue> values = entry.getValue();
            checkCompositesAndDatatypes(subjectIri, propertyIri, values, rules, violations);
            checkDataEnumerations(subjectIri, propertyIri, values, rules, violations);
        }
        checkDataRestrictions(subjectIri, classIri, attributes, rules, violations);
        checkFunctionalData(subjectIri, classIri, attributes, rules, violations);
        checkClosedEnumerationClass(subjectIri, classIri, rules, violations);
    }

    static void checkLinkObjectEnumeration(
            LinkRecord link, String objectClassIri, ValidationRules rules, List<Violation> violations) {
        checkIndividualInEnumerationClasses(
                link.subjectIri(), link.propertyIri(), link.objectIri(), objectClassIri, rules, violations);
    }

    private static void checkCompositesAndDatatypes(
            String subjectIri,
            String propertyIri,
            List<AttributeValue> values,
            ValidationRules rules,
            List<Violation> violations) {
        List<PropertyRange> datatypeRanges = datatypeRanges(rules, propertyIri);
        for (AttributeValue value : values) {
            if (isComposite(value.kind())) {
                violations.add(new Violation(
                        "DATATYPE_MISMATCH",
                        subjectIri,
                        propertyIri,
                        "value kind " + value.kind() + " is not a scalar"));
                continue;
            }
            for (PropertyRange range : datatypeRanges) {
                if (hasDatatypeEnumeration(rules, range.rangeIri())) {
                    continue;
                }
                if (!matchesDatatype(range.rangeIri(), value.kind())) {
                    violations.add(new Violation(
                            "DATATYPE_MISMATCH",
                            subjectIri,
                            propertyIri,
                            "value kind " + value.kind() + " does not match " + range.rangeIri()));
                }
            }
        }
    }

    private static void checkDataEnumerations(
            String subjectIri,
            String propertyIri,
            List<AttributeValue> values,
            ValidationRules rules,
            List<Violation> violations) {
        List<Set<EnumerationMember>> groups = new ArrayList<>();
        groups.addAll(rules.enumerations(OwnerKind.DATA_PROPERTY, propertyIri));
        for (PropertyRange range : datatypeRanges(rules, propertyIri)) {
            groups.addAll(rules.enumerations(OwnerKind.DATATYPE, range.rangeIri()));
        }
        if (groups.isEmpty()) {
            return;
        }
        for (AttributeValue value : values) {
            if (!inAllLiteralGroups(value, groups)) {
                violations.add(new Violation(
                        "NOT_IN_ENUMERATION",
                        subjectIri,
                        propertyIri,
                        "value " + display(value) + " is not in the enumeration of " + propertyIri));
            }
        }
    }

    private static void checkDataRestrictions(
            String subjectIri,
            String classIri,
            Map<String, List<AttributeValue>> attributes,
            ValidationRules rules,
            List<Violation> violations) {
        for (ClassRestriction restriction : rules.restrictionsFor(classIri)) {
            if (restriction.kind() != PropertyKind.DATA_PROPERTY) {
                continue;
            }
            List<AttributeValue> values = attributes.getOrDefault(restriction.propertyIri(), List.of());
            int count = countMatching(values, restriction.fillerIri(), rules);
            if (restriction.minCount() != null && count < restriction.minCount()) {
                violations.add(cardinality(
                        "MIN_CARDINALITY",
                        subjectIri,
                        classIri,
                        restriction.propertyIri(),
                        "min",
                        restriction.minCount(),
                        count));
            }
            if (restriction.maxCount() != null && count > restriction.maxCount()) {
                violations.add(cardinality(
                        "MAX_CARDINALITY",
                        subjectIri,
                        classIri,
                        restriction.propertyIri(),
                        "max",
                        restriction.maxCount(),
                        count));
            }
        }
    }

    private static void checkFunctionalData(
            String subjectIri,
            String classIri,
            Map<String, List<AttributeValue>> attributes,
            ValidationRules rules,
            List<Violation> violations) {
        for (Map.Entry<String, List<AttributeValue>> entry : attributes.entrySet()) {
            String propertyIri = entry.getKey();
            if (!rules.dataPropertyExists(propertyIri) || !rules.isFunctional(propertyIri)) {
                continue;
            }
            int count = entry.getValue().size();
            if (count > 1) {
                violations.add(cardinality("MAX_CARDINALITY", subjectIri, classIri, propertyIri, "max", 1, count));
            }
        }
    }

    private static void checkClosedEnumerationClass(
            String subjectIri, String classIri, ValidationRules rules, List<Violation> violations) {
        checkIndividualInEnumerationClasses(subjectIri, "", subjectIri, classIri, rules, violations);
    }

    private static void checkIndividualInEnumerationClasses(
            String subjectIri,
            String propertyIri,
            String individualIri,
            String classIri,
            ValidationRules rules,
            List<Violation> violations) {
        for (String ancestor : rules.ancestorClosure(classIri)) {
            List<Set<EnumerationMember>> groups = rules.enumerations(OwnerKind.CLASS, ancestor);
            if (groups.isEmpty()) {
                continue;
            }
            if (!inAllIndividualGroups(individualIri, groups)) {
                violations.add(new Violation(
                        "NOT_IN_ENUMERATION",
                        subjectIri,
                        propertyIri,
                        individualIri + " is not in the enumeration of " + ancestor));
            }
        }
    }

    private static int countMatching(List<AttributeValue> values, String fillerIri, ValidationRules rules) {
        if (fillerIri == null || fillerIri.isBlank()) {
            return values.size();
        }
        int count = 0;
        for (AttributeValue value : values) {
            if (matchesFiller(value, fillerIri, rules)) {
                count++;
            }
        }
        return count;
    }

    private static boolean matchesFiller(AttributeValue value, String fillerIri, ValidationRules rules) {
        if (isComposite(value.kind())) {
            return false;
        }
        if (hasDatatypeEnumeration(rules, fillerIri)) {
            return inAllLiteralGroups(value, rules.enumerations(OwnerKind.DATATYPE, fillerIri));
        }
        return matchesDatatype(fillerIri, value.kind());
    }

    private static boolean inAllLiteralGroups(AttributeValue value, List<Set<EnumerationMember>> groups) {
        for (Set<EnumerationMember> group : groups) {
            if (!inLiteralGroup(value, group)) {
                return false;
            }
        }
        return true;
    }

    private static boolean inLiteralGroup(AttributeValue value, Set<EnumerationMember> group) {
        for (EnumerationMember member : group) {
            if (LiteralMatch.equalsMember(value, member)) {
                return true;
            }
        }
        return false;
    }

    private static boolean inAllIndividualGroups(String individualIri, List<Set<EnumerationMember>> groups) {
        for (Set<EnumerationMember> group : groups) {
            if (!containsIndividual(group, individualIri)) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsIndividual(Set<EnumerationMember> group, String individualIri) {
        for (EnumerationMember member : group) {
            if (member.kind() == MemberKind.INDIVIDUAL && member.member().equals(individualIri)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasDatatypeEnumeration(ValidationRules rules, String datatypeIri) {
        return !rules.enumerations(OwnerKind.DATATYPE, datatypeIri).isEmpty();
    }

    private static List<PropertyRange> datatypeRanges(ValidationRules rules, String propertyIri) {
        return rules.ranges(propertyIri).stream()
                .filter(range -> range.kind() == RangeKind.DATATYPE)
                .toList();
    }

    private static boolean isComposite(ValueKind kind) {
        return kind == ValueKind.NULL || kind == ValueKind.OBJECT || kind == ValueKind.ARRAY;
    }

    private static String display(AttributeValue value) {
        if (value.lexical().isEmpty()) {
            return value.kind().name();
        }
        return value.lexical();
    }

    private static Violation cardinality(
            String code,
            String subjectIri,
            String classIri,
            String propertyIri,
            String bound,
            int expected,
            int actual) {
        return new Violation(
                code,
                subjectIri,
                propertyIri,
                "class " + classIri + " property " + propertyIri + " expected " + bound + " " + expected + ", found "
                        + actual);
    }
}
