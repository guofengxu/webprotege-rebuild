package wprebuild.app.tag;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import wprebuild.kernel.id.ProjectId;

/** Persistence for {@code entity_tag} (BS-23 / P6-92). */
public interface EntityTagRepository {

    List<EntityTag> listByEntity(ProjectId projectId, String entityIri, String entityType);

    List<EntityTag> listByIris(ProjectId projectId, Collection<String> iris);

    List<EntityTag> listByTagId(ProjectId projectId, UUID tagId);

    /**
     * Applies a from→to diff to the entity's explicit tags: remove {@code from ∖ to}, add {@code
     * to ∖ from}. Tags not in {@code from} are left untouched (BS-23).
     */
    List<EntityTag> applyDiff(
            ProjectId projectId, String entityIri, String entityType, Set<UUID> fromTagIds, Set<UUID> toTagIds);

    /**
     * Removes {@code tagId} from every entity in the project. Returns the number of rows deleted.
     */
    int removeByTagId(ProjectId projectId, UUID tagId);
}
