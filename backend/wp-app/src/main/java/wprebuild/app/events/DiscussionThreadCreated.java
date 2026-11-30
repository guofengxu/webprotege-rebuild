package wprebuild.app.events;

import java.util.Objects;
import java.util.UUID;

/**
 * A new entity discussion thread was created (BS-20).
 *
 * <p>{@code revNo} is the project head at publish time (no new revision).
 *
 * <p>GateGuard facts: called by EventTranslator, ProjectEventsController, ResponseSchemasCustomizer;
 * Glob found none under events/; no data files; user asked 完成下一个任务卡.
 */
public record DiscussionThreadCreated(
        String type, long revNo, UUID threadId, EventEntity entity, EventDiscussionComment firstComment)
        implements ProjectEvent {

    public DiscussionThreadCreated(long revNo, UUID threadId, EventEntity entity, EventDiscussionComment firstComment) {
        this("DiscussionThreadCreated", revNo, threadId, entity, firstComment);
    }

    public DiscussionThreadCreated {
        if (!"DiscussionThreadCreated".equals(type)) {
            throw new IllegalArgumentException("type must be DiscussionThreadCreated");
        }
        if (revNo < 0) {
            throw new IllegalArgumentException("revision number must be >= 0");
        }
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(entity, "entity");
        Objects.requireNonNull(firstComment, "first comment");
    }
}
