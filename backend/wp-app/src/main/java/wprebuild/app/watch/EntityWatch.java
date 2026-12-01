package wprebuild.app.watch;

import java.time.Instant;
import java.util.Objects;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/** One {@code entity_watch} row (BS-21). */
public record EntityWatch(
        ProjectId projectId,
        UserId userId,
        String entityIri,
        String entityType,
        WatchType watchType,
        Instant createdAt,
        Instant updatedAt) {

    public EntityWatch {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(userId, "user id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(watchType, "watch type");
        Objects.requireNonNull(createdAt, "created at");
        Objects.requireNonNull(updatedAt, "updated at");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (entityType.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
    }
}
