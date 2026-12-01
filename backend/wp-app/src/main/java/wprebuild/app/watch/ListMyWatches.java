package wprebuild.app.watch;

import java.util.List;
import java.util.Objects;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Lists the current user's watches in a project. Requires {@code WATCH_CHANGES}.
 *
 * <p>GateGuard facts: executed by WatchController and ListMyWatchesHandler; Glob found none; no
 * data files; user asked {@code 完成下一个任务卡}.
 */
public record ListMyWatches(ProjectId projectId) implements Command<List<EntityWatchItem>> {

    public ListMyWatches {
        Objects.requireNonNull(projectId, "project id");
    }
}
