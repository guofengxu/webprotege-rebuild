package wprebuild.app.projection;

import java.util.List;
import java.util.Objects;

/**
 * Immutable rows for one project's derived ontology projection (ADR-013). True source remains the
 * revision log; these tables are rebuildable at any time.
 */
public record ProjectionSnapshot(
        List<EntityRow> entities,
        List<LabelRow> labels,
        List<HierarchyEdgeRow> hierarchyEdges,
        List<DomainRow> domains,
        List<RangeRow> ranges,
        List<RestrictionRow> restrictions,
        List<FunctionalPropertyRow> functional,
        List<EnumerationMemberRow> enumerations) {

    public ProjectionSnapshot {
        entities = List.copyOf(Objects.requireNonNull(entities, "entities"));
        labels = List.copyOf(Objects.requireNonNull(labels, "labels"));
        hierarchyEdges = List.copyOf(Objects.requireNonNull(hierarchyEdges, "hierarchyEdges"));
        domains = List.copyOf(Objects.requireNonNull(domains, "domains"));
        ranges = List.copyOf(Objects.requireNonNull(ranges, "ranges"));
        restrictions = List.copyOf(Objects.requireNonNull(restrictions, "restrictions"));
        functional = List.copyOf(Objects.requireNonNull(functional, "functional"));
        enumerations = List.copyOf(Objects.requireNonNull(enumerations, "enumerations"));
    }

    public record EntityRow(String iri, String entityType, boolean deprecated) {
        public EntityRow {
            Objects.requireNonNull(iri, "iri");
            Objects.requireNonNull(entityType, "entityType");
        }
    }

    public record LabelRow(String iri, String propertyIri, String lang, String value) {
        public LabelRow {
            Objects.requireNonNull(iri, "iri");
            Objects.requireNonNull(propertyIri, "propertyIri");
            Objects.requireNonNull(lang, "lang");
            Objects.requireNonNull(value, "value");
        }
    }

    public record HierarchyEdgeRow(String hierarchy, String childIri, String parentIri) {
        public HierarchyEdgeRow {
            Objects.requireNonNull(hierarchy, "hierarchy");
            Objects.requireNonNull(childIri, "childIri");
            Objects.requireNonNull(parentIri, "parentIri");
        }
    }

    public record DomainRow(String propertyIri, String classIri) {
        public DomainRow {
            Objects.requireNonNull(propertyIri, "propertyIri");
            Objects.requireNonNull(classIri, "classIri");
        }
    }

    public record RangeRow(String propertyIri, String rangeIri, String rangeKind) {
        public RangeRow {
            Objects.requireNonNull(propertyIri, "propertyIri");
            Objects.requireNonNull(rangeIri, "rangeIri");
            Objects.requireNonNull(rangeKind, "rangeKind");
        }
    }

    public record RestrictionRow(
            String classIri,
            String propertyIri,
            String propertyKind,
            Integer minCount,
            Integer maxCount,
            String fillerIri) {
        public RestrictionRow {
            Objects.requireNonNull(classIri, "classIri");
            Objects.requireNonNull(propertyIri, "propertyIri");
            Objects.requireNonNull(propertyKind, "propertyKind");
            if (minCount == null && maxCount == null) {
                throw new IllegalArgumentException("minCount or maxCount required");
            }
            if (minCount != null && minCount < 1) {
                throw new IllegalArgumentException("minCount must be >= 1");
            }
            if (maxCount != null && maxCount < 0) {
                throw new IllegalArgumentException("maxCount must be >= 0");
            }
        }
    }

    public record FunctionalPropertyRow(String propertyIri, String propertyKind) {
        public FunctionalPropertyRow {
            Objects.requireNonNull(propertyIri, "propertyIri");
            Objects.requireNonNull(propertyKind, "propertyKind");
        }
    }

    public record EnumerationMemberRow(
            String ownerIri,
            String ownerKind,
            int enumerationNo,
            String memberKind,
            String member,
            String datatypeIri) {
        public EnumerationMemberRow {
            Objects.requireNonNull(ownerIri, "ownerIri");
            Objects.requireNonNull(ownerKind, "ownerKind");
            Objects.requireNonNull(memberKind, "memberKind");
            Objects.requireNonNull(member, "member");
            if (enumerationNo < 1) {
                throw new IllegalArgumentException("enumerationNo must be >= 1");
            }
            if ("LITERAL".equals(memberKind)) {
                Objects.requireNonNull(datatypeIri, "datatypeIri");
            } else if (datatypeIri != null) {
                throw new IllegalArgumentException("datatypeIri only for LITERAL");
            }
        }
    }
}
