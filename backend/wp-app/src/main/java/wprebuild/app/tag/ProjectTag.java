package wprebuild.app.tag;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import wprebuild.kernel.id.ProjectId;

/** One {@code project_tag} row (BS-23). {@code criteriaJson} is stored, never evaluated. */
public record ProjectTag(
        UUID tagId,
        ProjectId projectId,
        String label,
        String description,
        String color,
        String backgroundColor,
        String criteriaJson,
        Instant createdAt,
        Instant updatedAt) {

    public ProjectTag {
        Objects.requireNonNull(tagId, "tag id");
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(criteriaJson, "criteria json");
        Objects.requireNonNull(createdAt, "created at");
        Objects.requireNonNull(updatedAt, "updated at");
        if (label.isBlank()) {
            throw new IllegalArgumentException("label must not be blank");
        }
    }
}
