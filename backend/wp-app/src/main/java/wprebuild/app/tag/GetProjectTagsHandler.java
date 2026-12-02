package wprebuild.app.tag;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link GetProjectTags}.
 *
 * <p>GateGuard facts: registered by CommandBus; Glob found none; no data files; user asked
 * {@code 完成下一个任务卡}.
 */
@Component
class GetProjectTagsHandler implements CommandHandler<GetProjectTags, List<ProjectTag>> {

    private final ProjectTagRepository tags;

    GetProjectTagsHandler(ProjectTagRepository tags) {
        this.tags = Objects.requireNonNull(tags, "tags");
    }

    @Override
    public Class<GetProjectTags> commandType() {
        return GetProjectTags.class;
    }

    @Override
    public Optional<ProjectId> project(GetProjectTags command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(GetProjectTags command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public List<ProjectTag> handle(GetProjectTags command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        return tags.listByProject(command.projectId());
    }
}
