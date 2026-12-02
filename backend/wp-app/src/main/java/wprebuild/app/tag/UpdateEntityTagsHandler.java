package wprebuild.app.tag;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link UpdateEntityTags}. Publishes {@link EntityTagsChangedEvent} when the explicit set
 * changes.
 *
 * <p>GateGuard facts: registered by CommandBus; writes entity_tag; Glob found none; no data files;
 * user asked {@code 完成下一个任务卡}.
 */
@Component
class UpdateEntityTagsHandler implements CommandHandler<UpdateEntityTags, EntityTagView> {

    private final EntityTagRepository entityTags;
    private final TagViews views;
    private final TagEventPublisher events;

    UpdateEntityTagsHandler(EntityTagRepository entityTags, TagViews views, TagEventPublisher events) {
        this.entityTags = Objects.requireNonNull(entityTags, "entity tags");
        this.views = Objects.requireNonNull(views, "views");
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    public Class<UpdateEntityTags> commandType() {
        return UpdateEntityTags.class;
    }

    @Override
    public Optional<ProjectId> project(UpdateEntityTags command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(UpdateEntityTags command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.EDIT_ENTITY_TAGS);
    }

    @Override
    @Transactional
    public EntityTagView handle(UpdateEntityTags command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        TagEntities.Target target = TagEntities.parse(command.entityIri(), command.entityType());
        Set<UUID> before = ids(views.explicit(command.projectId(), target));
        entityTags.applyDiff(
                command.projectId(), target.iri(), target.storedType(), command.fromTagIds(), command.toTagIds());
        EntityTagView view = views.view(command.projectId(), target);
        if (!before.equals(ids(view.tags()))) {
            events.publishAfterCommit(
                    new EntityTagsChangedEvent(command.projectId(), view.entityIri(), view.entityType(), view.tags()));
        }
        return view;
    }

    private static Set<UUID> ids(List<ProjectTag> tags) {
        Set<UUID> ids = new HashSet<>();
        for (ProjectTag tag : tags) {
            ids.add(tag.tagId());
        }
        return ids;
    }
}
