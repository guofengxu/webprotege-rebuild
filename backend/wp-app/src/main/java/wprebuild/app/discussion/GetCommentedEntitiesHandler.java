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
 * Handles {@link GetCommentedEntities}.
 *
 * <p>GateGuard facts: registered by CommandBus; reads commented-entity aggregates; user asked
 * 完成下一个任务卡.
 */
@Component
class GetCommentedEntitiesHandler implements CommandHandler<GetCommentedEntities, CommentedEntityPage> {

    private final DiscussionThreadRepository threads;

    GetCommentedEntitiesHandler(DiscussionThreadRepository threads) {
        this.threads = Objects.requireNonNull(threads, "threads");
    }

    @Override
    public Class<GetCommentedEntities> commandType() {
        return GetCommentedEntities.class;
    }

    @Override
    public Optional<ProjectId> project(GetCommentedEntities command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(GetCommentedEntities command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_OBJECT_COMMENT);
    }

    @Override
    public CommentedEntityPage handle(GetCommentedEntities command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        List<CommentedEntitySummary> all = threads.listCommentedEntities(command.projectId());
        int from = Math.min(command.page() * command.size(), all.size());
        int to = Math.min(from + command.size(), all.size());
        return new CommentedEntityPage(all.subList(from, to), command.page(), command.size(), all.size());
    }
}
