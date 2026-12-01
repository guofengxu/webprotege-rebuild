package wprebuild.app.web.openapi;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Documentation-only shapes for entity watch REST JSON (P6-86).
 *
 * <p>GateGuard facts: referenced by WatchController OpenAPI annotations and
 * OpenApiResponseSchemasTest; Glob found none; no data files; user asked {@code 完成下一个任务卡}.
 */
public final class WatchSchemas {

    private WatchSchemas() {}

    @Schema(
            name = "EntityWatchResponse",
            requiredProperties = {"entity", "entityType", "displayName"})
    public record EntityWatchResponse(
            String entity,
            String entityType,

            @Schema(
                    nullable = true,
                    allowableValues = {"ENTITY", "BRANCH"})
            String watchType,

            String displayName) {}

    @Schema(
            name = "SetEntityWatchRequest",
            requiredProperties = {"entity", "entityType"})
    public record SetEntityWatchRequest(
            String entity,
            String entityType,

            @Schema(
                    nullable = true,
                    allowableValues = {"ENTITY", "BRANCH"})
            String watchType) {}
}
