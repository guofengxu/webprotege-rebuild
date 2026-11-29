package wprebuild.app.discussion;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import wprebuild.kernel.id.UserId;

/** One row in {@code entity_discussion_comment}. */
public record DiscussionComment(
        UUID commentId,
        UUID threadId,
        UserId createdBy,
        Instant createdAt,
        Optional<Instant> updatedAt,
        String body,
        String renderedBody,
        int position) {

    public DiscussionComment {
        Objects.requireNonNull(commentId, "comment id");
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(createdBy, "created by");
        Objects.requireNonNull(createdAt, "created at");
        Objects.requireNonNull(updatedAt, "updated at");
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(renderedBody, "rendered body");
        if (position < 0) {
            throw new IllegalArgumentException("position must be non-negative");
        }
    }
}
