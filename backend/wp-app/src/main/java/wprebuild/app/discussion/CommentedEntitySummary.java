package wprebuild.app.discussion;

import java.time.Instant;
import java.util.Objects;
import wprebuild.kernel.id.UserId;

/** Aggregate of discussion activity for one entity in a project (BS-19). */
public record CommentedEntitySummary(
        String entityIri,
        String entityType,
        int totalThreadCount,
        int openThreadCount,
        int totalCommentCount,
        Instant lastModified,
        UserId lastModifiedBy) {

    public CommentedEntitySummary {
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(lastModified, "last modified");
        Objects.requireNonNull(lastModifiedBy, "last modified by");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (entityType.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
        if (totalThreadCount < 0 || openThreadCount < 0 || totalCommentCount < 0) {
            throw new IllegalArgumentException("counts must be non-negative");
        }
    }
}
