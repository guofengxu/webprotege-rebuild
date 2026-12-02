package wprebuild.app.tag;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import wprebuild.kernel.id.ProjectId;

/** One {@code entity_tag} row: an explicit tag on one entity (BS-23). */
public record EntityTag(ProjectId projectId, String entityIri, String entityType, UUID tagId, Instant createdAt) {

    public EntityTag {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(tagId, "tag id");
        Objects.requireNonNull(createdAt, "created at");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (entityType.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
    }
}
