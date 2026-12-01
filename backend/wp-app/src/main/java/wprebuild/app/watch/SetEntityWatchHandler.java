package wprebuild.app.watch;

import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link SetEntityWatch}. Does not publish Spring events (BS-21).
 *
 * <p>GateGuard facts: registered by CommandBus; writes entity_watch; Glob found none; no data
 * files; user asked {@code 完成下一个任务卡}.
 */
@Component
class SetEntityWatchHandler implements CommandHandler<SetEntityWatch, EntityWatchItem> {

    private final WatchRepository watches;
    private final WatchViews views;

    SetEntityWatchHandler(WatchRepository watches, WatchViews views) {
        this.watches = Objects.requireNonNull(watches, "watches");
        this.views = Objects.requireNonNull(views, "views");
    }

    @Override
    public Class<SetEntityWatch> commandType() {
        return SetEntityWatch.class;
    }

    @Override
    public Optional<ProjectId> project(SetEntityWatch command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(SetEntityWatch command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.WATCH_CHANGES);
    }

    @Override
    @Transactional
    public EntityWatchItem handle(SetEntityWatch command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        WatchNamedEntities.Target target = WatchNamedEntities.parse(command.entityIri(), command.entityType());
        String iri = target.iri().toString();
        String storedType = target.storedType();
        if (command.watchType() == null) {
            watches.deleteByUserAndEntity(command.projectId(), context.user(), iri, storedType);
        } else {
            watches.upsert(command.projectId(), context.user(), iri, storedType, command.watchType());
        }
        return views.item(command.projectId(), target, command.watchType());
    }
}
