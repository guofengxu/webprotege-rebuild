package wprebuild.app.discussion;

import java.util.Objects;
import java.util.UUID;
import wprebuild.kernel.id.ProjectId;

/**
 * Spring domain event after a comment is edited (BS-20 / P6-76).
 *
 * <p>GateGuard facts: called by EditCommentHandler and DiscussionApiTest.EventCapture; Glob found
 * none; no data files; user asked 完成下一个任务卡.
 */
public record CommentUpdatedEvent(ProjectId projectId, UUID threadId, DiscussionComment comment) {

    public CommentUpdatedEvent {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(comment, "comment");
    }
}
