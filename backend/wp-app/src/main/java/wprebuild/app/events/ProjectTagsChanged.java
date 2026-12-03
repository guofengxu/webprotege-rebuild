package wprebuild.app.events;

import java.util.List;
import java.util.Objects;

/**
 * Project tag catalogue replaced and actually changed (BS-24).
 *
 * <p>{@code revNo} is the project head at publish time (no new revision).
 *
 * <p>GateGuard facts: called by EventTranslator, ProjectEventsController, ResponseSchemasCustomizer,
 * ProjectEvent, TagEventsTest; Glob found ProjectTagsChangedEvent in tag/ (domain event, not
 * ProjectEvent); no data files; user asked 完成下一个任务卡.
 */
public record ProjectTagsChanged(String type, long revNo, List<EventTagSummary> tags) implements ProjectEvent {

    public ProjectTagsChanged(long revNo, List<EventTagSummary> tags) {
        this("ProjectTagsChanged", revNo, tags);
    }

    public ProjectTagsChanged {
        if (!"ProjectTagsChanged".equals(type)) {
            throw new IllegalArgumentException("type must be ProjectTagsChanged");
        }
        if (revNo < 0) {
            throw new IllegalArgumentException("revision number must be >= 0");
        }
        Objects.requireNonNull(tags, "tags");
        tags = List.copyOf(tags);
    }
}
