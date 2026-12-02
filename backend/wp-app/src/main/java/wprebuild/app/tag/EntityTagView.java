package wprebuild.app.tag;

import java.util.List;
import java.util.Objects;

/**
 * Explicit tags on one entity, resolved against the project catalogue (orphans dropped) (BS-23).
 *
 * <p>GateGuard facts: returned by GetEntityTagsHandler and UpdateEntityTagsHandler; mapped by
 * TagController; Glob found none; no data files; user asked {@code 完成下一个任务卡}.
 */
public record EntityTagView(String entityIri, String entityType, List<ProjectTag> tags) {

    public EntityTagView {
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(tags, "tags");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (entityType.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
        tags = List.copyOf(tags);
    }
}
