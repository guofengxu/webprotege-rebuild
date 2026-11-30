package wprebuild.app.events;

import java.util.Objects;
import java.util.UUID;

/**
 * A comment was posted on an entity discussion thread (BS-20).
 *
 * <p>{@code revNo} is the project head at publish time (no new revision).
 *
 * <p>GateGuard facts: called by EventTranslator, ProjectEventsController, ResponseSchemasCustomizer,
 * DiscussionEventsTest; Glob found none under events/; no data files; user asked 完成下一个任务卡.
 */
public record CommentPosted(
        String type,
        long revNo,
        UUID threadId,
        EventEntity entity,
        EventDiscussionComment comment,
        int entityCommentCount,
        int openThreadCommentCount)
        implements ProjectEvent {

    public CommentPosted(
            long revNo,
            UUID threadId,
            EventEntity entity,
            EventDiscussionComment comment,
            int entityCommentCount,
            int openThreadCommentCount) {
        this("CommentPosted", revNo, threadId, entity, comment, entityCommentCount, openThreadCommentCount);
    }

    public CommentPosted {
        if (!"CommentPosted".equals(type)) {
            throw new IllegalArgumentException("type must be CommentPosted");
        }
        if (revNo < 0) {
            throw new IllegalArgumentException("revision number must be >= 0");
        }
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(entity, "entity");
        Objects.requireNonNull(comment, "comment");
        if (entityCommentCount < 0 || openThreadCommentCount < 0) {
            throw new IllegalArgumentException("counts must be non-negative");
        }
    }
}
