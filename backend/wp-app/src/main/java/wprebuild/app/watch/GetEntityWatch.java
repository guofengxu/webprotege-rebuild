package wprebuild.app.watch;

import java.util.Objects;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Reads the current user's watch on one named entity. Requires {@code WATCH_CHANGES}.
 *
 * <p>GateGuard facts: executed by WatchController and GetEntityWatchHandler; Glob found none; no
 * data files; user asked {@code 完成下一个任务卡}.
 */
public record GetEntityWatch(ProjectId projectId, String entityIri, String entityType)
        implements Command<EntityWatchItem> {

    public GetEntityWatch {
        Objects.requireNonNull(projectId, "project id");
        WatchNamedEntities.parse(entityIri, entityType);
    }
}
