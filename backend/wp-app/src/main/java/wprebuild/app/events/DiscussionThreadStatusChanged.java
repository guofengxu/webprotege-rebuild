package wprebuild.app.events;

import java.util.Objects;
import java.util.UUID;

/**
 * An entity discussion thread was opened or closed (BS-20).
 *
 * <p>{@code revNo} is the project head at publish time (no new revision). {@code status} is {@code
 * OPEN} or {@code CLOSED}.
 *
 * <p>GateGuard facts: called by EventTranslator, ProjectEventsController, ResponseSchemasCustomizer;
 * Glob found none under events/; no data files; user asked 完成下一个任务卡.
 */
public record DiscussionThreadStatusChanged(
        String type, long revNo, UUID threadId, EventEntity entity, String status, int openCommentCount)
        implements ProjectEvent {

    public DiscussionThreadStatusChanged(
            long revNo, UUID threadId, EventEntity entity, String status, int openCommentCount) {
        this("DiscussionThreadStatusChanged", revNo, threadId, entity, status, openCommentCount);
    }

    public DiscussionThreadStatusChanged {
        if (!"DiscussionThreadStatusChanged".equals(type)) {
            throw new IllegalArgumentException("type must be DiscussionThreadStatusChanged");
        }
        if (revNo < 0) {
            throw new IllegalArgumentException("revision number must be >= 0");
        }
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(entity, "entity");
        Objects.requireNonNull(status, "status");
        if (!"OPEN".equals(status) && !"CLOSED".equals(status)) {
            throw new IllegalArgumentException("status must be OPEN or CLOSED");
        }
        if (openCommentCount < 0) {
            throw new IllegalArgumentException("open comment count must be non-negative");
        }
    }
}
