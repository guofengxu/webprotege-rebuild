package wprebuild.app.watch;

import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link GetEntityWatch}.
 *
 * <p>GateGuard facts: registered by CommandBus; Glob found none; no data files; user asked
 * {@code 完成下一个任务卡}.
 */
@Component
class GetEntityWatchHandler implements CommandHandler<GetEntityWatch, EntityWatchItem> {

    private final WatchRepository watches;
    private final WatchViews views;

    GetEntityWatchHandler(WatchRepository watches, WatchViews views) {
        this.watches = Objects.requireNonNull(watches, "watches");
        this.views = Objects.requireNonNull(views, "views");
    }

    @Override
    public Class<GetEntityWatch> commandType() {
        return GetEntityWatch.class;
    }

    @Override
    public Optional<ProjectId> project(GetEntityWatch command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(GetEntityWatch command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.WATCH_CHANGES);
    }

    @Override
    public EntityWatchItem handle(GetEntityWatch command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        WatchNamedEntities.Target target = WatchNamedEntities.parse(command.entityIri(), command.entityType());
        WatchType watchType = watches.findByUserAndEntity(
                        command.projectId(), context.user(), target.iri().toString(), target.storedType())
                .map(EntityWatch::watchType)
                .orElse(null);
        return views.item(command.projectId(), target, watchType);
    }
}
