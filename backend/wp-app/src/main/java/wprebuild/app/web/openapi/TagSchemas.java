package wprebuild.app.web.openapi;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Documentation-only shapes for project and entity tag REST JSON (P6-94).
 *
 * <p>GateGuard facts: referenced by TagController OpenAPI annotations and
 * OpenApiResponseSchemasTest; Glob found none; no data files; user asked {@code 完成下一个任务卡}.
 */
public final class TagSchemas {

    private TagSchemas() {}

    @Schema(
            name = "ProjectTagResponse",
            requiredProperties = {"tagId", "label", "description", "criteria"})
    public record ProjectTagResponse(
            UUID tagId,
            String label,
            String description,
            @Schema(nullable = true) String color,
            @Schema(nullable = true) String backgroundColor,

            @Schema(description = "Stored matching criteria JSON; not evaluated in this release")
            JsonNode criteria) {}

    @Schema(
            name = "SetProjectTagRequest",
            requiredProperties = {"label"})
    public record SetProjectTagRequest(
            @Schema(nullable = true, description = "Omit to allocate a new tag id")
            UUID tagId,

            String label,
            String description,
            @Schema(nullable = true) String color,
            @Schema(nullable = true) String backgroundColor,

            @Schema(nullable = true, description = "Opaque criteria JSON; defaults to []")
            JsonNode criteria) {}

    @Schema(
            name = "EntityTagsResponse",
            requiredProperties = {"entity", "entityType", "tags"})
    public record EntityTagsResponse(String entity, String entityType, List<ProjectTagResponse> tags) {}

    @Schema(
            name = "UpdateEntityTagsRequest",
            requiredProperties = {"entity", "entityType", "from", "to"})
    public record UpdateEntityTagsRequest(String entity, String entityType, List<UUID> from, List<UUID> to) {}
}
