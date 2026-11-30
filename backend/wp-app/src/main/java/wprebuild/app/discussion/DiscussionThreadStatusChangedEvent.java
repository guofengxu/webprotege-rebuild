package wprebuild.app.discussion;

import java.util.Objects;
import java.util.UUID;
import wprebuild.kernel.id.ProjectId;

/**
 * Spring domain event after a thread status change (BS-20 / P6-76).
 *
 * <p>GateGuard facts: called by SetDiscussionThreadStatusHandler and DiscussionApiTest.EventCapture;
 * Glob found none; no data files; user asked 完成下一个任务卡.
 */
public record DiscussionThreadStatusChangedEvent(
        ProjectId projectId,
        UUID threadId,
        String entityIri,
        String entityType,
        DiscussionStatus status,
        int openCommentCount) {

    public DiscussionThreadStatusChangedEvent {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(status, "status");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (entityType.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
        if (openCommentCount < 0) {
            throw new IllegalArgumentException("open comment count must be non-negative");
        }
    }
}
