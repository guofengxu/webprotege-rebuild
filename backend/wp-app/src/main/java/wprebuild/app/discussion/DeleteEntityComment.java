package wprebuild.app.discussion;

import java.util.Objects;
import java.util.UUID;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Deletes the caller's own comment. Requires {@code EDIT_OWN_OBJECT_COMMENT} plus author check.
 *
 * <p>GateGuard facts: called by DiscussionController and DeleteEntityCommentHandler; Glob found
 * none; no data files; user asked 完成下一个任务卡.
 */
public record DeleteEntityComment(ProjectId projectId, UUID threadId, UUID commentId) implements Command<Void> {

    public DeleteEntityComment {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(commentId, "comment id");
    }
}
