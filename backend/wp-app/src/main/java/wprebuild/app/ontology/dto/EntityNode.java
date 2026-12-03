package wprebuild.app.ontology.dto;

import java.util.List;
import java.util.Objects;

/**
 * One entity as shown in a hierarchy or search result.
 *
 * <p>{@code entityType} is the OWL entity type name ({@code CLASS}, {@code OBJECT_PROPERTY}, and so
 * on). {@code deprecated} is true when the entity has an {@code owl:deprecated true} annotation.
 * {@code tags} is the explicit tag summary; ontology and search producers leave it empty and the
 * web layer fills it for hierarchy and search responses (P6-95 / BS-23).
 *
 * <p>GateGuard facts: constructed by HierarchyQuery, SearchEntitiesHandler, frame/MCP paths;
 * enriched by EntityNodeTagEnricher; Glob found EntityRef; no data files; user asked
 * {@code 完成下一个任务卡}.
 */
public record EntityNode(
        String iri,
        String entityType,
        String displayName,
        boolean hasChildren,
        boolean deprecated,
        List<EntityTagSummary> tags) {

    public EntityNode {
        Objects.requireNonNull(iri, "iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(displayName, "display name");
        if (iri.isBlank()) {
            throw new IllegalArgumentException("iri is blank");
        }
        if (entityType.isBlank()) {
            throw new IllegalArgumentException("entity type is blank");
        }
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public EntityNode(String iri, String entityType, String displayName, boolean hasChildren, boolean deprecated) {
        this(iri, entityType, displayName, hasChildren, deprecated, List.of());
    }

    public EntityNode withTags(List<EntityTagSummary> tags) {
        return new EntityNode(iri, entityType, displayName, hasChildren, deprecated, tags);
    }
}
