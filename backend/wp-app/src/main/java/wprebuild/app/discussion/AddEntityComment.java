package wprebuild.app.discussion;

import java.util.Objects;
import java.util.UUID;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Appends a comment to an existing thread. Requires {@code CREATE_OBJECT_COMMENT}.
 *
 * <p>GateGuard facts: called by DiscussionController and AddEntityCommentHandler; Glob found none;
 * no data files; user asked 完成下一个任务卡.
 */
public record AddEntityComment(ProjectId projectId, UUID threadId, String body) implements Command<DiscussionComment> {

    public AddEntityComment {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(body, "body");
    }
}
