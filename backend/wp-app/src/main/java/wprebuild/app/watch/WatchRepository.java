package wprebuild.app.watch;

import java.util.List;
import java.util.Optional;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/** Persistence for {@code entity_watch} (BS-21 / P6-84). */
public interface WatchRepository {

    List<EntityWatch> listByUser(ProjectId projectId, UserId userId);

    List<EntityWatch> findByEntity(ProjectId projectId, String entityIri, String entityType);

    /** Current user's watch on one entity, if any. Called by GetEntityWatchHandler. */
    Optional<EntityWatch> findByUserAndEntity(ProjectId projectId, UserId userId, String entityIri, String entityType);

    List<EntityWatch> listByProject(ProjectId projectId);

    /**
     * Inserts or replaces the watch type for this user and entity. One user may hold at most one
     * watch per entity (BS-21).
     */
    EntityWatch upsert(ProjectId projectId, UserId userId, String entityIri, String entityType, WatchType watchType);

    /**
     * Deletes the row matching the unique key and {@code watchType}. Returns {@code false} when no
     * such row existed.
     */
    boolean delete(ProjectId projectId, UserId userId, String entityIri, String entityType, WatchType watchType);

    /** Deletes the current user's row for this entity, regardless of {@code watch_type}. */
    boolean deleteByUserAndEntity(ProjectId projectId, UserId userId, String entityIri, String entityType);
}
