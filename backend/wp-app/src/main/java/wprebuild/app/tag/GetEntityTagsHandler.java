package wprebuild.app.tag;

import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link GetEntityTags}. Returns only explicit tags; criteria are not evaluated (BS-23).
 *
 * <p>GateGuard facts: registered by CommandBus; Glob found none; no data files; user asked
 * {@code 完成下一个任务卡}.
 */
@Component
class GetEntityTagsHandler implements CommandHandler<GetEntityTags, EntityTagView> {

    private final TagViews views;

    GetEntityTagsHandler(TagViews views) {
        this.views = Objects.requireNonNull(views, "views");
    }

    @Override
    public Class<GetEntityTags> commandType() {
        return GetEntityTags.class;
    }

    @Override
    public Optional<ProjectId> project(GetEntityTags command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(GetEntityTags command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public EntityTagView handle(GetEntityTags command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        TagEntities.Target target = TagEntities.parse(command.entityIri(), command.entityType());
        return views.view(command.projectId(), target);
    }
}
