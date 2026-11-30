package wprebuild.app.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import wprebuild.app.bus.CommandBus;
import wprebuild.app.discussion.AddEntityComment;
import wprebuild.app.discussion.CommentedEntityPage;
import wprebuild.app.discussion.CommentedEntitySummary;
import wprebuild.app.discussion.CreateEntityDiscussionThread;
import wprebuild.app.discussion.DeleteEntityComment;
import wprebuild.app.discussion.DiscussionComment;
import wprebuild.app.discussion.DiscussionStatus;
import wprebuild.app.discussion.DiscussionThread;
import wprebuild.app.discussion.EditComment;
import wprebuild.app.discussion.GetCommentedEntities;
import wprebuild.app.discussion.GetEntityDiscussionThreads;
import wprebuild.app.discussion.SetDiscussionThreadStatus;
import wprebuild.app.web.openapi.DiscussionSchemas.AddDiscussionCommentRequest;
import wprebuild.app.web.openapi.DiscussionSchemas.CommentedEntityPageResponse;
import wprebuild.app.web.openapi.DiscussionSchemas.CommentedEntityResponse;
import wprebuild.app.web.openapi.DiscussionSchemas.CreateDiscussionThreadRequest;
import wprebuild.app.web.openapi.DiscussionSchemas.DiscussionCommentResponse;
import wprebuild.app.web.openapi.DiscussionSchemas.DiscussionThreadResponse;
import wprebuild.app.web.openapi.DiscussionSchemas.EditDiscussionCommentRequest;
import wprebuild.app.web.openapi.DiscussionSchemas.SetDiscussionThreadStatusRequest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Entity discussion REST API (P6-76 / BS-19). Permission is checked by {@link CommandBus}.
 *
 * <p>GateGuard facts: called by DiscussionApiTest and OpenApiResponseSchemasTest; Glob found none;
 * no data files; user asked 完成下一个任务卡.
 */
@RestController
@RequestMapping("/api/projects/{projectId}/discussions")
@Tag(name = "Discussions")
public class DiscussionController {

    private final CommandBus bus;

    public DiscussionController(CommandBus bus) {
        this.bus = Objects.requireNonNull(bus, "bus");
    }

    @Operation(summary = "List discussion threads for an entity", operationId = "listEntityDiscussionThreads")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = DiscussionThreadResponse.class))))
    @GetMapping("/threads")
    public ResponseEntity<?> listThreads(
            @PathVariable String projectId,
            @RequestParam("entity") String entity,
            @RequestParam("entityType") String entityType) {
        return withProject(projectId, (user, id) -> {
            String iri;
            String type;
            try {
                iri = requireText(entity, "entity");
                type = requireText(entityType, "entityType");
            } catch (IllegalArgumentException ex) {
                return invalid(ex.getMessage());
            }
            List<DiscussionThreadResponse> threads =
                    bus.execute(user, new GetEntityDiscussionThreads(id, iri, type)).stream()
                            .map(DiscussionController::toThread)
                            .toList();
            return ResponseEntity.ok(threads);
        });
    }

    @Operation(
            summary = "Create a discussion thread with a first comment",
            operationId = "createEntityDiscussionThread",
            requestBody =
                    @io.swagger.v3.oas.annotations.parameters.RequestBody(
                            required = true,
                            content =
                                    @Content(
                                            mediaType = "application/json",
                                            schema = @Schema(implementation = CreateDiscussionThreadRequest.class))))
    @ApiResponse(
            responseCode = "201",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = DiscussionThreadResponse.class))))
    @PostMapping(path = "/threads", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> createThread(
            @PathVariable String projectId, @RequestBody CreateDiscussionThreadRequest body) {
        return withProject(projectId, (user, id) -> {
            if (body == null) {
                return invalid("request body is required");
            }
            String iri;
            String type;
            String text;
            try {
                iri = requireText(body.entity(), "entity");
                type = requireText(body.entityType(), "entityType");
                text = requireBody(body.body());
            } catch (IllegalArgumentException ex) {
                return invalid(ex.getMessage());
            }
            List<DiscussionThreadResponse> threads =
                    bus.execute(user, new CreateEntityDiscussionThread(id, iri, type, text)).stream()
                            .map(DiscussionController::toThread)
                            .toList();
            return ResponseEntity.status(HttpStatus.CREATED).body(threads);
        });
    }

    @Operation(
            summary = "Add a comment to a discussion thread",
            operationId = "addEntityDiscussionComment",
            requestBody =
                    @io.swagger.v3.oas.annotations.parameters.RequestBody(
                            required = true,
                            content =
                                    @Content(
                                            mediaType = "application/json",
                                            schema = @Schema(implementation = AddDiscussionCommentRequest.class))))
    @ApiResponse(
            responseCode = "201",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = DiscussionCommentResponse.class)))
    @PostMapping(path = "/threads/{threadId}/comments", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> addComment(
            @PathVariable String projectId,
            @PathVariable UUID threadId,
            @RequestBody AddDiscussionCommentRequest body) {
        return withProject(projectId, (user, id) -> {
            if (body == null) {
                return invalid("request body is required");
            }
            String text;
            try {
                text = requireBody(body.body());
            } catch (IllegalArgumentException ex) {
                return invalid(ex.getMessage());
            }
            DiscussionComment comment = bus.execute(user, new AddEntityComment(id, threadId, text));
            return ResponseEntity.status(HttpStatus.CREATED).body(toComment(comment));
        });
    }

    @Operation(
            summary = "Edit own discussion comment",
            operationId = "editEntityDiscussionComment",
            requestBody =
                    @io.swagger.v3.oas.annotations.parameters.RequestBody(
                            required = true,
                            content =
                                    @Content(
                                            mediaType = "application/json",
                                            schema = @Schema(implementation = EditDiscussionCommentRequest.class))))
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = DiscussionCommentResponse.class)))
    @PutMapping(path = "/threads/{threadId}/comments/{commentId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> editComment(
            @PathVariable String projectId,
            @PathVariable UUID threadId,
            @PathVariable UUID commentId,
            @RequestBody EditDiscussionCommentRequest body) {
        return withProject(projectId, (user, id) -> {
            if (body == null) {
                return invalid("request body is required");
            }
            String text;
            try {
                text = requireBody(body.body());
            } catch (IllegalArgumentException ex) {
                return invalid(ex.getMessage());
            }
            DiscussionComment comment = bus.execute(user, new EditComment(id, threadId, commentId, text));
            return ResponseEntity.ok(toComment(comment));
        });
    }

    @Operation(summary = "Delete own discussion comment", operationId = "deleteEntityDiscussionComment")
    @ApiResponse(responseCode = "204", description = "Comment deleted", content = @Content)
    @DeleteMapping("/threads/{threadId}/comments/{commentId}")
    public ResponseEntity<?> deleteComment(
            @PathVariable String projectId, @PathVariable UUID threadId, @PathVariable UUID commentId) {
        return withProject(projectId, (user, id) -> {
            bus.execute(user, new DeleteEntityComment(id, threadId, commentId));
            return ResponseEntity.noContent().build();
        });
    }

    @Operation(
            summary = "Set discussion thread status",
            operationId = "setDiscussionThreadStatus",
            requestBody =
                    @io.swagger.v3.oas.annotations.parameters.RequestBody(
                            required = true,
                            content =
                                    @Content(
                                            mediaType = "application/json",
                                            schema = @Schema(implementation = SetDiscussionThreadStatusRequest.class))))
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = DiscussionThreadResponse.class)))
    @PutMapping(path = "/threads/{threadId}/status", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> setStatus(
            @PathVariable String projectId,
            @PathVariable UUID threadId,
            @RequestBody SetDiscussionThreadStatusRequest body) {
        return withProject(projectId, (user, id) -> {
            if (body == null) {
                return invalid("request body is required");
            }
            DiscussionStatus status;
            try {
                status = parseStatus(body.status());
            } catch (IllegalArgumentException ex) {
                return invalid(ex.getMessage());
            }
            DiscussionThread thread = bus.execute(user, new SetDiscussionThreadStatus(id, threadId, status));
            return ResponseEntity.ok(toThread(thread));
        });
    }

    @Operation(summary = "List entities with discussion comments", operationId = "listCommentedEntities")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CommentedEntityPageResponse.class)))
    @GetMapping("/commented-entities")
    public ResponseEntity<?> listCommentedEntities(
            @PathVariable String projectId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return withProject(projectId, (user, id) -> {
            CommentedEntityPage listed = bus.execute(user, new GetCommentedEntities(id, page, size));
            return ResponseEntity.ok(toPage(listed));
        });
    }

    private static DiscussionThreadResponse toThread(DiscussionThread thread) {
        return new DiscussionThreadResponse(
                thread.threadId(),
                thread.entityIri(),
                thread.entityType(),
                thread.status().name(),
                thread.comments().stream().map(DiscussionController::toComment).toList());
    }

    private static DiscussionCommentResponse toComment(DiscussionComment comment) {
        return new DiscussionCommentResponse(
                comment.commentId(),
                comment.createdBy().value(),
                comment.createdAt(),
                comment.updatedAt().orElse(null),
                comment.body(),
                comment.renderedBody());
    }

    private static CommentedEntityPageResponse toPage(CommentedEntityPage page) {
        return new CommentedEntityPageResponse(
                page.entities().stream().map(DiscussionController::toEntity).toList(),
                page.page(),
                page.size(),
                page.total());
    }

    private static CommentedEntityResponse toEntity(CommentedEntitySummary summary) {
        return new CommentedEntityResponse(
                summary.entityIri(),
                summary.entityType(),
                summary.totalThreadCount(),
                summary.openThreadCount(),
                summary.totalCommentCount(),
                summary.lastModified(),
                summary.lastModifiedBy().value());
    }

    private static DiscussionStatus parseStatus(String raw) {
        String value = requireText(raw, "status");
        try {
            return DiscussionStatus.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("status must be OPEN or CLOSED");
        }
    }

    private static String requireBody(String body) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("body must not be blank");
        }
        return body;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    private ResponseEntity<?> withProject(String projectId, ProjectAction action) {
        UserId user = currentUser();
        if (user == null) {
            return ApiProblems.of(ApiProblems.authenticationRequired());
        }
        final ProjectId id;
        try {
            id = ProjectId.of(projectId);
        } catch (IllegalArgumentException ex) {
            return invalid("project id is not a UUID");
        }
        try {
            return action.run(user, id);
        } catch (IllegalArgumentException ex) {
            return invalid(ex.getMessage());
        }
    }

    private static ResponseEntity<ProblemDetail> invalid(String detail) {
        ProblemDetail problem = ApiProblems.badRequest(detail);
        problem.setProperty("code", ProblemDetailsAdvice.VALIDATION_FAILED);
        return ApiProblems.of(problem);
    }

    private static UserId currentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return null;
        }
        try {
            return new UserId(authentication.getName());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    @FunctionalInterface
    private interface ProjectAction {
        ResponseEntity<?> run(UserId user, ProjectId projectId);
    }
}
