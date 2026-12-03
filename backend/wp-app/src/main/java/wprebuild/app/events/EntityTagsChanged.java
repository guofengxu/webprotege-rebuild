package wprebuild.app.events;

import java.util.List;
import java.util.Objects;

/**
 * An entity's explicit tag set changed by diff or catalogue strip (BS-24).
 *
 * <p>{@code revNo} is the project head at publish time (no new revision).
 *
 * <p>GateGuard facts: called by EventTranslator, ProjectEventsController, ResponseSchemasCustomizer,
 * ProjectEvent, TagEventsTest; Glob found EntityTagsChangedEvent in tag/ (domain event, not
 * ProjectEvent); no data files; user asked 完成下一个任务卡.
 */
public record EntityTagsChanged(String type, long revNo, EventEntity entity, List<EventTagSummary> tags)
        implements ProjectEvent {

    public EntityTagsChanged(long revNo, EventEntity entity, List<EventTagSummary> tags) {
        this("EntityTagsChanged", revNo, entity, tags);
    }

    public EntityTagsChanged {
        if (!"EntityTagsChanged".equals(type)) {
            throw new IllegalArgumentException("type must be EntityTagsChanged");
        }
        if (revNo < 0) {
            throw new IllegalArgumentException("revision number must be >= 0");
        }
        Objects.requireNonNull(entity, "entity");
        Objects.requireNonNull(tags, "tags");
        tags = List.copyOf(tags);
    }
}
