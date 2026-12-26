package wprebuild.instances.rules;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import wprebuild.instances.PostWriteCheck;
import wprebuild.instances.TouchedSubjects;
import wprebuild.instances.rules.EnumerationMember.MemberKind;

/**
 * Batch-end object-property cardinality check (ADR-016 §5). Locks touched subjects, counts current
 * links, and throws {@link InstanceValidationException} so the write transaction rolls back.
 */
public final class ObjectCardinalityCheck implements PostWriteCheck {

    private static final String INCOMING_SQL =
            "select distinct subject_iri from links where object_iri = any(?) and valid_to is null";
    private static final String LOCK_SQL = """
            with keys as materialized (
                select distinct hashtextextended(s, 0) as k
                from unnest(?::text[]) as s
            )
            select pg_advisory_xact_lock(k) from keys order by k
            """;
    private static final String CLASSES_SQL =
            "select iri, class_iri from instances where iri = any(?) and valid_to is null";
    private static final String LINKS_SQL = """
            select l.subject_iri, l.property_iri, l.object_iri, i.class_iri
            from links l
            left join instances i on i.iri = l.object_iri and i.valid_to is null
            where l.subject_iri = any(?) and l.valid_to is null
            """;

    private final ValidationRules rules;

    public ObjectCardinalityCheck(ValidationRules rules) {
        this.rules = Objects.requireNonNull(rules, "rules");
    }

    @Override
    public void verify(Connection connection, TouchedSubjects touched) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(touched, "touched");
        if (!rules.hasObjectCardinalityRules() || touched.subjects().isEmpty()) {
            return;
        }
        Set<String> subjects = new LinkedHashSet<>(touched.subjects());
        if (rules.hasQualifiedObjectRestrictions() && !touched.upsertedIris().isEmpty()) {
            subjects.addAll(incomingSubjects(connection, touched.upsertedIris()));
        }
        lockSubjects(connection, subjects);
        Map<String, String> instanceClasses = loadClasses(connection, subjects);
        List<OpenLink> links = loadLinks(connection, subjects);
        List<Violation> violations = countViolations(subjects, instanceClasses, touched.linkSubjectClasses(), links);
        if (!violations.isEmpty()) {
            throw new InstanceValidationException(violations);
        }
    }

    private Set<String> incomingSubjects(Connection connection, Set<String> upsertedIris) throws SQLException {
        Set<String> incoming = new LinkedHashSet<>();
        try (PreparedStatement ps = connection.prepareStatement(INCOMING_SQL)) {
            setTextArray(ps, 1, upsertedIris);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    incoming.add(rs.getString(1));
                }
            }
        }
        return incoming;
    }

    private static void lockSubjects(Connection connection, Set<String> subjects) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(LOCK_SQL)) {
            setTextArray(ps, 1, subjects);
            int locked = 0;
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    locked++;
                }
            }
            if (locked == 0) {
                throw new IllegalStateException("advisory lock query returned no rows");
            }
        }
    }

    private static Map<String, String> loadClasses(Connection connection, Set<String> subjects) throws SQLException {
        Map<String, String> classes = new HashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(CLASSES_SQL)) {
            setTextArray(ps, 1, subjects);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    classes.put(rs.getString("iri"), rs.getString("class_iri"));
                }
            }
        }
        return classes;
    }

    private static List<OpenLink> loadLinks(Connection connection, Set<String> subjects) throws SQLException {
        List<OpenLink> links = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(LINKS_SQL)) {
            setTextArray(ps, 1, subjects);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    links.add(new OpenLink(
                            rs.getString("subject_iri"),
                            rs.getString("property_iri"),
                            rs.getString("object_iri"),
                            rs.getString("class_iri")));
                }
            }
        }
        return links;
    }

    private List<Violation> countViolations(
            Set<String> subjects,
            Map<String, String> instanceClasses,
            Map<String, String> linkSubjectClasses,
            List<OpenLink> links) {
        Map<String, List<OpenLink>> linksBySubject = new HashMap<>();
        for (OpenLink link : links) {
            linksBySubject
                    .computeIfAbsent(link.subjectIri(), key -> new ArrayList<>())
                    .add(link);
        }
        Map<String, Set<String>> descendantCache = new HashMap<>();
        List<Violation> violations = new ArrayList<>();
        for (String subject : subjects) {
            String classIri = instanceClasses.get(subject);
            if (classIri == null) {
                classIri = linkSubjectClasses.get(subject);
            }
            Map<String, List<OpenLink>> byProperty = groupByProperty(linksBySubject.getOrDefault(subject, List.of()));
            if (classIri != null) {
                addRestrictionViolations(subject, classIri, byProperty, descendantCache, violations);
            }
            addFunctionalViolations(subject, classIri, byProperty, violations);
        }
        violations.sort(Comparator.comparing(Violation::subjectIri).thenComparing(Violation::propertyIri));
        return violations;
    }

    private void addRestrictionViolations(
            String subject,
            String classIri,
            Map<String, List<OpenLink>> byProperty,
            Map<String, Set<String>> descendantCache,
            List<Violation> violations) {
        for (ClassRestriction restriction : rules.restrictionsFor(classIri)) {
            if (restriction.kind() != PropertyKind.OBJECT_PROPERTY) {
                continue;
            }
            List<OpenLink> propertyLinks = byProperty.getOrDefault(restriction.propertyIri(), List.of());
            int count = countMatching(propertyLinks, restriction.fillerIri(), descendantCache);
            if (restriction.minCount() != null && count < restriction.minCount()) {
                violations.add(ConstraintChecks.cardinality(
                        "MIN_CARDINALITY",
                        subject,
                        classIri,
                        restriction.propertyIri(),
                        "min",
                        restriction.minCount(),
                        count));
            }
            if (restriction.maxCount() != null && count > restriction.maxCount()) {
                violations.add(ConstraintChecks.cardinality(
                        "MAX_CARDINALITY",
                        subject,
                        classIri,
                        restriction.propertyIri(),
                        "max",
                        restriction.maxCount(),
                        count));
            }
        }
    }

    private void addFunctionalViolations(
            String subject, String classIri, Map<String, List<OpenLink>> byProperty, List<Violation> violations) {
        String classLabel = classIri == null ? "" : classIri;
        for (Map.Entry<String, List<OpenLink>> entry : byProperty.entrySet()) {
            String propertyIri = entry.getKey();
            if (!rules.objectPropertyExists(propertyIri) || !rules.isFunctional(propertyIri)) {
                continue;
            }
            int count = entry.getValue().size();
            if (count > 1) {
                violations.add(ConstraintChecks.cardinality(
                        "MAX_CARDINALITY", subject, classLabel, propertyIri, "max", 1, count));
            }
        }
    }

    private int countMatching(List<OpenLink> links, String fillerIri, Map<String, Set<String>> descendantCache) {
        if (fillerIri == null || fillerIri.isBlank()) {
            return links.size();
        }
        int count = 0;
        for (OpenLink link : links) {
            if (matchesFiller(link, fillerIri, descendantCache)) {
                count++;
            }
        }
        return count;
    }

    private boolean matchesFiller(OpenLink link, String fillerIri, Map<String, Set<String>> descendantCache) {
        Set<String> descendants = descendantCache.computeIfAbsent(fillerIri, rules::descendantClosure);
        if (link.objectClassIri() != null && descendants.contains(link.objectClassIri())) {
            return true;
        }
        for (String descendant : descendants) {
            if (isEnumerationMember(descendant, link.objectIri())) {
                return true;
            }
        }
        return false;
    }

    private boolean isEnumerationMember(String classIri, String individualIri) {
        List<Set<EnumerationMember>> groups = rules.enumerations(OwnerKind.CLASS, classIri);
        if (groups.isEmpty()) {
            return false;
        }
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

    private static Map<String, List<OpenLink>> groupByProperty(List<OpenLink> links) {
        Map<String, List<OpenLink>> byProperty = new LinkedHashMap<>();
        for (OpenLink link : links) {
            byProperty
                    .computeIfAbsent(link.propertyIri(), key -> new ArrayList<>())
                    .add(link);
        }
        return byProperty;
    }

    private static void setTextArray(PreparedStatement ps, int index, Set<String> values) throws SQLException {
        ps.setArray(index, ps.getConnection().createArrayOf("text", values.toArray(String[]::new)));
    }

    private record OpenLink(String subjectIri, String propertyIri, String objectIri, String objectClassIri) {}
}
