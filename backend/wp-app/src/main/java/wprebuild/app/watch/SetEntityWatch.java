package wprebuild.app.watch;

import java.util.Objects;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Replaces the current user's watch on one named entity. A null {@code watchType} clears it.
 * Requires {@code WATCH_CHANGES}. Does not publish domain or project events (BS-21).
 *
 * <p>GateGuard facts: executed by WatchController and SetEntityWatchHandler; Glob found none; no
 * data files; user asked {@code 完成下一个任务卡}.
 */
public record SetEntityWatch(ProjectId projectId, String entityIri, String entityType, WatchType watchType)
        implements Command<EntityWatchItem> {

    public SetEntityWatch {
        Objects.requireNonNull(projectId, "project id");
        WatchNamedEntities.parse(entityIri, entityType);
    }
}
