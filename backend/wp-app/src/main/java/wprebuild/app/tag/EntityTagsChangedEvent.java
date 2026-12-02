package wprebuild.app.tag;

import java.util.List;
import java.util.Objects;
import wprebuild.kernel.id.ProjectId;

/**
 * Spring domain event after an entity's explicit tags change (diff or catalogue strip) (BS-24 /
 * P6-94). {@code events} translates this in P6-96; this card does not extend {@code ProjectEvent}.
 *
 * <p>GateGuard facts: called by SetProjectTagsHandler, UpdateEntityTagsHandler, and
 * TagApiTest.EventCapture; Glob found no tag domain event; no data files; user asked
 * {@code 完成下一个任务卡}.
 */
public record EntityTagsChangedEvent(ProjectId projectId, String entityIri, String entityType, List<ProjectTag> tags) {

    public EntityTagsChangedEvent {
        Objects.requireNonNull(projectId, "project id");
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
