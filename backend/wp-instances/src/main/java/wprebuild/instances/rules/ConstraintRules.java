package wprebuild.instances.rules;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Indexed cardinality, functional-property and enumeration rows for one project's projection.
 */
final class ConstraintRules {

    private static final Comparator<ClassRestriction> RESTRICTION_ORDER = Comparator.comparing(
                    ClassRestriction::classIri)
            .thenComparing(ClassRestriction::propertyIri)
            .thenComparing(ClassRestriction::kind)
            .thenComparing(ClassRestriction::minCount, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(ClassRestriction::maxCount, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(ClassRestriction::fillerIri, Comparator.nullsFirst(Comparator.naturalOrder()));

    private final Map<String, List<ClassRestriction>> restrictionsByClass;
    private final Set<String> functionalProperties;
    private final Map<OwnerKey, List<Set<EnumerationMember>>> enumerationsByOwner;
    private final Map<String, Set<String>> childrenByParent;
    private final boolean hasObjectCardinalityRules;
    private final boolean hasQualifiedObjectRestrictions;

    ConstraintRules(
            List<ClassRestriction> restrictions,
            List<FunctionalProperty> functionalProperties,
            List<EnumerationRow> enumerationRows,
            Map<String, Set<String>> parentsByChild) {
        Objects.requireNonNull(restrictions, "restrictions");
        Objects.requireNonNull(functionalProperties, "functionalProperties");
        Objects.requireNonNull(enumerationRows, "enumerationRows");
        Objects.requireNonNull(parentsByChild, "parentsByChild");

        Set<String> functional = new HashSet<>();
        boolean objectCardinality = false;
        boolean qualifiedObject = false;
        for (FunctionalProperty property : functionalProperties) {
            functional.add(property.propertyIri());
            if (property.kind() == PropertyKind.OBJECT_PROPERTY) {
                objectCardinality = true;
            }
        }
        Map<String, List<ClassRestriction>> byClass = new HashMap<>();
        for (ClassRestriction restriction : restrictions) {
            byClass.computeIfAbsent(restriction.classIri(), key -> new ArrayList<>())
                    .add(restriction);
            if (restriction.kind() == PropertyKind.OBJECT_PROPERTY) {
                objectCardinality = true;
                if (restriction.fillerIri() != null) {
                    qualifiedObject = true;
                }
            }
        }
        Map<String, List<ClassRestriction>> indexed = new HashMap<>();
        byClass.forEach((classIri, rows) -> indexed.put(classIri, List.copyOf(rows)));
        this.restrictionsByClass = Map.copyOf(indexed);
        this.functionalProperties = Set.copyOf(functional);
        this.hasObjectCardinalityRules = objectCardinality;
        this.hasQualifiedObjectRestrictions = qualifiedObject;
        this.enumerationsByOwner = groupEnumerations(enumerationRows);
        this.childrenByParent = invertParents(parentsByChild);
    }

    List<ClassRestriction> restrictionsFor(Set<String> ancestorIris) {
        Objects.requireNonNull(ancestorIris, "ancestorIris");
        List<ClassRestriction> matched = new ArrayList<>();
        for (String ancestor : ancestorIris) {
            matched.addAll(restrictionsByClass.getOrDefault(ancestor, List.of()));
        }
        matched.sort(RESTRICTION_ORDER);
        return List.copyOf(matched);
    }

    boolean isFunctional(String propertyIri) {
        return functionalProperties.contains(Objects.requireNonNull(propertyIri, "propertyIri"));
    }

    List<Set<EnumerationMember>> enumerations(OwnerKind kind, String ownerIri) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(ownerIri, "ownerIri");
        return enumerationsByOwner.getOrDefault(new OwnerKey(kind, ownerIri), List.of());
    }

    boolean hasObjectCardinalityRules() {
        return hasObjectCardinalityRules;
    }

    boolean hasQualifiedObjectRestrictions() {
        return hasQualifiedObjectRestrictions;
    }

    Set<String> descendantClosure(String classIri) {
        Objects.requireNonNull(classIri, "classIri");
        Set<String> closure = new LinkedHashSet<>();
        Deque<String> pending = new ArrayDeque<>();
        pending.add(classIri);
        while (!pending.isEmpty()) {
            String current = pending.removeFirst();
            if (!closure.add(current)) {
                continue;
            }
            pending.addAll(childrenByParent.getOrDefault(current, Set.of()));
        }
        return Collections.unmodifiableSet(closure);
    }

    private static Map<OwnerKey, List<Set<EnumerationMember>>> groupEnumerations(List<EnumerationRow> rows) {
        Map<OwnerKey, NavigableMap<Integer, Set<EnumerationMember>>> grouped = new HashMap<>();
        for (EnumerationRow row : rows) {
            grouped.computeIfAbsent(new OwnerKey(row.ownerKind(), row.ownerIri()), key -> new TreeMap<>())
                    .computeIfAbsent(row.enumerationNo(), number -> new HashSet<>())
                    .add(row.member());
        }
        Map<OwnerKey, List<Set<EnumerationMember>>> enumerations = new HashMap<>();
        grouped.forEach((key, byNumber) -> {
            List<Set<EnumerationMember>> groups = new ArrayList<>();
            byNumber.values().forEach(members -> groups.add(Set.copyOf(members)));
            enumerations.put(key, List.copyOf(groups));
        });
        return Map.copyOf(enumerations);
    }

    private static Map<String, Set<String>> invertParents(Map<String, Set<String>> parentsByChild) {
        Map<String, Set<String>> childrenByParent = new HashMap<>();
        parentsByChild.forEach((child, parents) -> {
            for (String parent : parents) {
                childrenByParent.computeIfAbsent(parent, key -> new HashSet<>()).add(child);
            }
        });
        Map<String, Set<String>> copy = new HashMap<>();
        childrenByParent.forEach((parent, children) -> copy.put(parent, Set.copyOf(children)));
        return Map.copyOf(copy);
    }

    record FunctionalProperty(String propertyIri, PropertyKind kind) {
        FunctionalProperty {
            Objects.requireNonNull(propertyIri, "propertyIri");
            Objects.requireNonNull(kind, "kind");
        }
    }

    record EnumerationRow(OwnerKind ownerKind, String ownerIri, int enumerationNo, EnumerationMember member) {
        EnumerationRow {
            Objects.requireNonNull(ownerKind, "ownerKind");
            Objects.requireNonNull(ownerIri, "ownerIri");
            Objects.requireNonNull(member, "member");
        }
    }

    private record OwnerKey(OwnerKind kind, String ownerIri) {}
}
