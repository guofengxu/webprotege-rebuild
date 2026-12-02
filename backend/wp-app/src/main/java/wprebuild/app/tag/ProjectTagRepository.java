package wprebuild.app.tag;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import wprebuild.kernel.id.ProjectId;

/** Persistence for {@code project_tag} (BS-23 / P6-92). */
public interface ProjectTagRepository {

    List<ProjectTag> listByProject(ProjectId projectId);

    Optional<ProjectTag> findById(ProjectId projectId, UUID tagId);

    /** Inserts or replaces one catalogue entry. */
    ProjectTag save(ProjectId projectId, ProjectTagWrite write);

    /**
     * Replaces the project's tag catalogue. Tag ids absent from {@code tags} are deleted and
     * stripped from every {@code entity_tag} row in the project (BS-23).
     */
    void replaceAll(ProjectId projectId, List<ProjectTagWrite> tags);

    /**
     * Deletes the catalogue row and strips {@code tagId} from every {@code entity_tag} in the
     * project (BS-23). Returns {@code false} when no such catalogue row existed.
     */
    boolean delete(ProjectId projectId, UUID tagId);
}
