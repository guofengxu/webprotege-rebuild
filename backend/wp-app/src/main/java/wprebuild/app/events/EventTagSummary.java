package wprebuild.app.events;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;
import java.util.UUID;
import wprebuild.app.tag.ProjectTag;

/**
 * Tag summary on tag {@link ProjectEvent}s (BS-24). Same JSON shape as {@code EntityTagSummary}
 * (id, label, colours; no criteria).
 *
 * <p>GateGuard facts: called by ProjectTagsChanged, EntityTagsChanged and EventTranslator; Glob
 * found EntityTagSummary in ontology.dto (events must not depend on ontology :: dto); no data
 * files; user asked 完成下一个任务卡.
 */
@Schema(
        name = "EntityTagSummary",
        requiredProperties = {"tagId", "label"})
public record EventTagSummary(
        UUID tagId,
        String label,
        @Schema(nullable = true) String color,
        @Schema(nullable = true) String backgroundColor) {

    public EventTagSummary {
        Objects.requireNonNull(tagId, "tag id");
        Objects.requireNonNull(label, "label");
        if (label.isBlank()) {
            throw new IllegalArgumentException("label is blank");
        }
    }

    public static EventTagSummary from(ProjectTag tag) {
        Objects.requireNonNull(tag, "tag");
        return new EventTagSummary(tag.tagId(), tag.label(), tag.color(), tag.backgroundColor());
    }
}
