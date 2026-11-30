package wprebuild.app.events;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import wprebuild.app.discussion.DiscussionComment;

/**
 * Comment payload on discussion {@link ProjectEvent}s (BS-20). Same JSON shape as REST {@code
 * DiscussionCommentResponse}.
 *
 * <p>GateGuard facts: called by DiscussionThreadCreated, CommentPosted, CommentUpdated and
 * EventTranslator; Glob found none under events/; no data files; user asked 完成下一个任务卡.
 */
@Schema(
        name = "DiscussionCommentResponse",
        requiredProperties = {"commentId", "createdBy", "createdAt", "body", "renderedBody"})
public record EventDiscussionComment(
        UUID commentId,
        String createdBy,
        Instant createdAt,
        @Schema(nullable = true) Instant updatedAt,
        String body,
        String renderedBody) {

    public EventDiscussionComment {
        Objects.requireNonNull(commentId, "comment id");
        Objects.requireNonNull(createdBy, "created by");
        if (createdBy.isBlank()) {
            throw new IllegalArgumentException("created by is blank");
        }
        Objects.requireNonNull(createdAt, "created at");
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(renderedBody, "rendered body");
    }

    public static EventDiscussionComment from(DiscussionComment comment) {
        Objects.requireNonNull(comment, "comment");
        return new EventDiscussionComment(
                comment.commentId(),
                comment.createdBy().value(),
                comment.createdAt(),
                comment.updatedAt().orElse(null),
                comment.body(),
                comment.renderedBody());
    }
}
