package wprebuild.app.discussion;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import wprebuild.kernel.id.ProjectId;

/** Thread row plus ordered comments (BS-19). */
public record DiscussionThread(
        UUID threadId,
        ProjectId projectId,
        String entityIri,
        String entityType,
        DiscussionStatus status,
        List<DiscussionComment> comments) {

    public DiscussionThread {
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(comments, "comments");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (entityType.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
        for (DiscussionComment comment : comments) {
            Objects.requireNonNull(comment, "comment");
            if (!threadId.equals(comment.threadId())) {
                throw new IllegalArgumentException(
                        "comment thread id " + comment.threadId() + " does not match thread " + threadId);
            }
        }
        comments = List.copyOf(comments);
    }
}
