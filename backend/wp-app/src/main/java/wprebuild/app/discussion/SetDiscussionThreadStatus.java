package wprebuild.app.discussion;

import java.util.Objects;
import java.util.UUID;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Opens or closes a discussion thread. Requires {@code SET_OBJECT_COMMENT_STATUS}.
 *
 * <p>GateGuard facts: called by DiscussionController and SetDiscussionThreadStatusHandler; Glob
 * found none; no data files; user asked 完成下一个任务卡.
 */
public record SetDiscussionThreadStatus(ProjectId projectId, UUID threadId, DiscussionStatus status)
        implements Command<DiscussionThread> {

    public SetDiscussionThreadStatus {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(status, "status");
    }
}
