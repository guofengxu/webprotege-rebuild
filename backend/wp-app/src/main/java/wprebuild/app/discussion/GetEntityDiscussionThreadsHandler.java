package wprebuild.app.discussion;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link GetEntityDiscussionThreads}.
 *
 * <p>GateGuard facts: registered by CommandBus; Glob found none; no data files; user asked
 * 完成下一个任务卡.
 */
@Component
class GetEntityDiscussionThreadsHandler implements CommandHandler<GetEntityDiscussionThreads, List<DiscussionThread>> {

    private final DiscussionThreadRepository threads;

    GetEntityDiscussionThreadsHandler(DiscussionThreadRepository threads) {
        this.threads = Objects.requireNonNull(threads, "threads");
    }

    @Override
    public Class<GetEntityDiscussionThreads> commandType() {
        return GetEntityDiscussionThreads.class;
    }

    @Override
    public Optional<ProjectId> project(GetEntityDiscussionThreads command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(GetEntityDiscussionThreads command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_OBJECT_COMMENT);
    }

    @Override
    public List<DiscussionThread> handle(GetEntityDiscussionThreads command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        return threads.findThreadsByEntity(command.projectId(), command.entityIri(), command.entityType());
    }
}
