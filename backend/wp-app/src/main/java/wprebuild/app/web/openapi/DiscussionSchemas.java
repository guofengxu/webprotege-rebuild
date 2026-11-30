package wprebuild.app.web.openapi;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Documentation-only shapes for entity discussion REST JSON (P6-76).
 *
 * <p>GateGuard facts: referenced by DiscussionController OpenAPI annotations and
 * OpenApiResponseSchemasTest; Glob found none; no data files; user asked 完成下一个任务卡.
 */
public final class DiscussionSchemas {

    private DiscussionSchemas() {}

    @Schema(
            name = "DiscussionCommentResponse",
            requiredProperties = {"commentId", "createdBy", "createdAt", "body", "renderedBody"})
    public record DiscussionCommentResponse(
            UUID commentId,
            String createdBy,
            Instant createdAt,
            @Schema(nullable = true) Instant updatedAt,
            String body,
            String renderedBody) {}

    @Schema(
            name = "DiscussionThreadResponse",
            requiredProperties = {"threadId", "entity", "entityType", "status", "comments"})
    public record DiscussionThreadResponse(
            UUID threadId,
            String entity,
            String entityType,
            @Schema(allowableValues = {"OPEN", "CLOSED"}) String status,
            List<DiscussionCommentResponse> comments) {}

    @Schema(
            name = "CreateDiscussionThreadRequest",
            requiredProperties = {"entity", "entityType", "body"})
    public record CreateDiscussionThreadRequest(String entity, String entityType, String body) {}

    @Schema(
            name = "AddDiscussionCommentRequest",
            requiredProperties = {"body"})
    public record AddDiscussionCommentRequest(String body) {}

    @Schema(
            name = "EditDiscussionCommentRequest",
            requiredProperties = {"body"})
    public record EditDiscussionCommentRequest(String body) {}

    @Schema(
            name = "SetDiscussionThreadStatusRequest",
            requiredProperties = {"status"})
    public record SetDiscussionThreadStatusRequest(
            @Schema(allowableValues = {"OPEN", "CLOSED"}) String status) {}

    @Schema(
            name = "CommentedEntityResponse",
            requiredProperties = {
                "entity",
                "entityType",
                "totalThreadCount",
                "openThreadCount",
                "totalCommentCount",
                "lastModified",
                "lastModifiedBy"
            })
    public record CommentedEntityResponse(
            String entity,
            String entityType,
            int totalThreadCount,
            int openThreadCount,
            int totalCommentCount,
            Instant lastModified,
            String lastModifiedBy) {}

    @Schema(
            name = "CommentedEntityPageResponse",
            requiredProperties = {"entities", "page", "size", "total"})
    public record CommentedEntityPageResponse(List<CommentedEntityResponse> entities, int page, int size, long total) {}
}
