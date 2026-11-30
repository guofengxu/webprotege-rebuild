package wprebuild.app.events;

import java.util.Objects;
import java.util.UUID;

/**
 * A discussion comment was edited (BS-20).
 *
 * <p>{@code revNo} is the project head at publish time (no new revision).
 *
 * <p>GateGuard facts: called by EventTranslator, ProjectEventsController, ResponseSchemasCustomizer;
 * Glob found none under events/; no data files; user asked 完成下一个任务卡.
 */
public record CommentUpdated(String type, long revNo, UUID threadId, EventDiscussionComment comment)
        implements ProjectEvent {

    public CommentUpdated(long revNo, UUID threadId, EventDiscussionComment comment) {
        this("CommentUpdated", revNo, threadId, comment);
    }

    public CommentUpdated {
        if (!"CommentUpdated".equals(type)) {
            throw new IllegalArgumentException("type must be CommentUpdated");
        }
        if (revNo < 0) {
            throw new IllegalArgumentException("revision number must be >= 0");
        }
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(comment, "comment");
    }
}
