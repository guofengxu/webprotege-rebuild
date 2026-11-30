package wprebuild.app.discussion;

import java.util.Objects;
import java.util.UUID;
import wprebuild.kernel.id.ProjectId;

/**
 * Spring domain event after a comment is deleted (BS-20 / P6-76).
 *
 * <p>GateGuard facts: called by DeleteEntityCommentHandler and DiscussionApiTest.EventCapture; Glob
 * found none; no data files; user asked 完成下一个任务卡.
 */
public record CommentDeletedEvent(
        ProjectId projectId, UUID threadId, UUID commentId, String entityIri, String entityType) {

    public CommentDeletedEvent {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(commentId, "comment id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (entityType.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
    }
}
