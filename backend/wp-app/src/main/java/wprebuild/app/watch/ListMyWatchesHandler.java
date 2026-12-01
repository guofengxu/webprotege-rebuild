package wprebuild.app.watch;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link ListMyWatches}.
 *
 * <p>GateGuard facts: registered by CommandBus; Glob found none; no data files; user asked
 * {@code 完成下一个任务卡}.
 */
@Component
class ListMyWatchesHandler implements CommandHandler<ListMyWatches, List<EntityWatchItem>> {

    private final WatchRepository watches;
    private final WatchViews views;

    ListMyWatchesHandler(WatchRepository watches, WatchViews views) {
        this.watches = Objects.requireNonNull(watches, "watches");
        this.views = Objects.requireNonNull(views, "views");
    }

    @Override
    public Class<ListMyWatches> commandType() {
        return ListMyWatches.class;
    }

    @Override
    public Optional<ProjectId> project(ListMyWatches command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(ListMyWatches command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.WATCH_CHANGES);
    }

    @Override
    public List<EntityWatchItem> handle(ListMyWatches command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        return views.items(command.projectId(), watches.listByUser(command.projectId(), context.user()));
    }
}
