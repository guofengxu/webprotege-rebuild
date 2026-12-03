package wprebuild.app.tag;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 * Handles {@link SetProjectTags}. Strips dropped tag ids from every entity and publishes domain
 * events when the catalogue or an entity's explicit set changes (BS-23 / BS-24).
 *
 * <p>GateGuard facts: registered by CommandBus; writes project_tag and entity_tag; Glob found none;
 * no data files; user asked {@code 完成下一个任务卡}.
 */
@Component
class SetProjectTagsHandler implements CommandHandler<SetProjectTags, List<ProjectTag>> {

    private final ProjectTagRepository tags;
    private final EntityTagRepository entityTags;
    private final TagViews views;
    private final TagEventPublisher events;

    SetProjectTagsHandler(
            ProjectTagRepository tags, EntityTagRepository entityTags, TagViews views, TagEventPublisher events) {
        this.tags = Objects.requireNonNull(tags, "tags");
        this.entityTags = Objects.requireNonNull(entityTags, "entity tags");
        this.views = Objects.requireNonNull(views, "views");
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    public Class<SetProjectTags> commandType() {
        return SetProjectTags.class;
    }

    @Override
    public Optional<ProjectId> project(SetProjectTags command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(SetProjectTags command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.EDIT_PROJECT_TAGS);
    }

    @Override
    @Transactional
    public List<ProjectTag> handle(SetProjectTags command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        ProjectId projectId = command.projectId();
        List<ProjectTag> before = tags.listByProject(projectId);
        List<ProjectTagWrite> writes = new ArrayList<>();
        Set<UUID> kept = new HashSet<>();
        Set<String> labels = new HashSet<>();
        for (ProjectTagDraft draft : command.tags()) {
            Objects.requireNonNull(draft, "tag draft");
            String label = draft.label() == null ? "" : draft.label().strip();
            if (label.isBlank()) {
                throw new IllegalArgumentException("label must not be blank");
            }
            String unique = label.toLowerCase(Locale.ROOT);
            if (!labels.add(unique)) {
                throw new IllegalArgumentException("duplicate label: " + label);
            }
            UUID tagId = draft.tagId() == null ? UUID.randomUUID() : draft.tagId();
            if (!kept.add(tagId)) {
                throw new IllegalArgumentException("duplicate tag id: " + tagId);
            }
            writes.add(new ProjectTagWrite(
                    tagId,
                    label,
                    draft.description() == null ? "" : draft.description(),
                    draft.color(),
                    draft.backgroundColor(),
                    criteriaJson(draft.criteriaJson())));
        }
        Set<EntityKey> stripped = new LinkedHashSet<>();
        for (ProjectTag existing : before) {
            if (!kept.contains(existing.tagId())) {
                for (EntityTag row : entityTags.listByTagId(projectId, existing.tagId())) {
                    stripped.add(new EntityKey(row.entityIri(), row.entityType()));
                }
            }
        }
        tags.replaceAll(projectId, writes);
        List<ProjectTag> after = tags.listByProject(projectId);
        // One after-commit batch so EventTranslator can hub.publish catalogue + strip entity
        // events together (P6-96 / long-poll at head).
        List<Object> batch = new ArrayList<>();
        if (!sameCatalogue(before, after)) {
            batch.add(new ProjectTagsChangedEvent(projectId, after));
        }
        for (EntityKey entity : stripped) {
            TagEntities.Target target = TagEntities.fromStored(entity.iri(), entity.storedType());
            List<ProjectTag> remaining = views.explicit(projectId, target);
            batch.add(new EntityTagsChangedEvent(projectId, target.iri(), target.apiType(), remaining));
        }
        if (!batch.isEmpty()) {
            events.publishAfterCommit(new TagDomainEventsCommitted(projectId, batch));
        }
        return after;
    }

    private static String criteriaJson(String raw) {
        return raw == null || raw.isBlank() ? "[]" : raw;
    }

    private static boolean sameCatalogue(List<ProjectTag> before, List<ProjectTag> after) {
        if (before.size() != after.size()) {
            return false;
        }
        Map<UUID, ProjectTag> next = new HashMap<>();
        for (ProjectTag tag : after) {
            next.put(tag.tagId(), tag);
        }
        for (ProjectTag tag : before) {
            ProjectTag other = next.get(tag.tagId());
            if (other == null
                    || !tag.label().equals(other.label())
                    || !tag.description().equals(other.description())
                    || !Objects.equals(tag.color(), other.color())
                    || !Objects.equals(tag.backgroundColor(), other.backgroundColor())
                    || !tag.criteriaJson().equals(other.criteriaJson())) {
                return false;
            }
        }
        return true;
    }

    private record EntityKey(String iri, String storedType) {}
}
