package wprebuild.app.tag;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Applies a from→to diff to one entity's explicit tags. Requires {@code EDIT_ENTITY_TAGS} (BS-23
 * correction: the old action did not declare this). Does not write a revision.
 *
 * <p>GateGuard facts: executed by TagController and UpdateEntityTagsHandler; Glob found none; no
 * data files; user asked {@code 完成下一个任务卡}.
 */
public record UpdateEntityTags(
        ProjectId projectId, String entityIri, String entityType, Set<UUID> fromTagIds, Set<UUID> toTagIds)
        implements Command<EntityTagView> {

    public UpdateEntityTags {
        Objects.requireNonNull(projectId, "project id");
        TagEntities.parse(entityIri, entityType);
        Objects.requireNonNull(fromTagIds, "from tag ids");
        Objects.requireNonNull(toTagIds, "to tag ids");
        fromTagIds = Set.copyOf(fromTagIds);
        toTagIds = Set.copyOf(toTagIds);
    }
}
