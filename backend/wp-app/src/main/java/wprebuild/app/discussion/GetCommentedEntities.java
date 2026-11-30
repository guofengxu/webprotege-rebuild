package wprebuild.app.discussion;

import java.util.Objects;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Lists entities that have at least one comment. Requires {@code VIEW_OBJECT_COMMENT}.
 *
 * <p>GateGuard facts: called by DiscussionController and GetCommentedEntitiesHandler; Glob found
 * none; no data files; user asked 完成下一个任务卡.
 */
public record GetCommentedEntities(ProjectId projectId, int page, int size) implements Command<CommentedEntityPage> {

    public GetCommentedEntities {
        Objects.requireNonNull(projectId, "project id");
        if (page < 0) {
            throw new IllegalArgumentException("page must be at least 0");
        }
        if (size < 1 || size > CommentedEntityPage.MAX_SIZE) {
            throw new IllegalArgumentException("size must be from 1 to " + CommentedEntityPage.MAX_SIZE);
        }
    }
}
