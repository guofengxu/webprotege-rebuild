package wprebuild.app.events;

import java.util.Objects;
import java.util.UUID;

/**
 * A discussion comment was deleted (BS-20; new-system event).
 *
 * <p>{@code revNo} is the project head at publish time (no new revision).
 *
 * <p>GateGuard facts: called by EventTranslator, ProjectEventsController, ResponseSchemasCustomizer;
 * Glob found none under events/; no data files; user asked 完成下一个任务卡.
 */
public record CommentDeleted(String type, long revNo, UUID threadId, UUID commentId, EventEntity entity)
        implements ProjectEvent {

    public CommentDeleted(long revNo, UUID threadId, UUID commentId, EventEntity entity) {
        this("CommentDeleted", revNo, threadId, commentId, entity);
    }

    public CommentDeleted {
        if (!"CommentDeleted".equals(type)) {
            throw new IllegalArgumentException("type must be CommentDeleted");
        }
        if (revNo < 0) {
            throw new IllegalArgumentException("revision number must be >= 0");
        }
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(commentId, "comment id");
        Objects.requireNonNull(entity, "entity");
    }
}
