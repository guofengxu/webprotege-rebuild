package wprebuild.app.tag;

import java.util.Objects;
import java.util.UUID;

/** Input for {@link ProjectTagRepository#save} and {@link ProjectTagRepository#replaceAll}. */
public record ProjectTagWrite(
        UUID tagId, String label, String description, String color, String backgroundColor, String criteriaJson) {

    public ProjectTagWrite {
        Objects.requireNonNull(tagId, "tag id");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(criteriaJson, "criteria json");
        if (label.isBlank()) {
            throw new IllegalArgumentException("label must not be blank");
        }
    }
}
