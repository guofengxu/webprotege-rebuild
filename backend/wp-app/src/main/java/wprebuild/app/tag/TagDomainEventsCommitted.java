package wprebuild.app.tag;

import java.util.List;
import java.util.Objects;
import wprebuild.kernel.id.ProjectId;

/**
 * One after-commit batch of tag domain events from a catalogue replace (BS-24 / P6-96).
 *
 * <p>{@code EventTranslator} publishes the whole batch in a single {@code hub.publish} so a
 * long-poll waiter at head receives {@code ProjectTagsChanged} and any strip {@code
 * EntityTagsChanged} together (same pattern as discussion create-thread pairing).
 *
 * <p>Payload entries are {@link ProjectTagsChangedEvent} and/or {@link EntityTagsChangedEvent}
 * instances; they are not re-published as separate Spring events.
 *
 * <p>GateGuard facts: called by SetProjectTagsHandler, EventTranslator, TagApiTest.EventCapture;
 * Glob found none; no data files; user asked 完成下一个任务卡.
 */
public record TagDomainEventsCommitted(ProjectId projectId, List<Object> events) {

    public TagDomainEventsCommitted {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(events, "events");
        if (events.isEmpty()) {
            throw new IllegalArgumentException("events must not be empty");
        }
        for (Object event : events) {
            Objects.requireNonNull(event, "event");
            if (!(event instanceof ProjectTagsChangedEvent) && !(event instanceof EntityTagsChangedEvent)) {
                throw new IllegalArgumentException(
                        "unsupported tag domain event: " + event.getClass().getName());
            }
        }
        events = List.copyOf(events);
    }
}
