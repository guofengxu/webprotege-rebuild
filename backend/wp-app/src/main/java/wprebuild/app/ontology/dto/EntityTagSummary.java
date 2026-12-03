package wprebuild.app.ontology.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;
import java.util.UUID;

/**
 * Explicit tag shown on an {@link EntityNode}. Criteria are omitted; producers that do not look up
 * tags send an empty list (P6-95 / BS-23).
 *
 * <p>GateGuard facts: referenced by EntityNode, EntityNodeTagEnricher, OpenApiResponseSchemasTest;
 * Glob found ProjectTagResponse in TagSchemas; no data files; user asked {@code 完成下一个任务卡}.
 */
@Schema(
        name = "EntityTagSummary",
        requiredProperties = {"tagId", "label"})
public record EntityTagSummary(
        UUID tagId,
        String label,
        @Schema(nullable = true) String color,
        @Schema(nullable = true) String backgroundColor) {

    public EntityTagSummary {
        Objects.requireNonNull(tagId, "tag id");
        Objects.requireNonNull(label, "label");
        if (label.isBlank()) {
            throw new IllegalArgumentException("label is blank");
        }
    }
}
