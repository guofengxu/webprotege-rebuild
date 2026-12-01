package wprebuild.app.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Objects;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import wprebuild.app.bus.CommandBus;
import wprebuild.app.watch.EntityWatchItem;
import wprebuild.app.watch.GetEntityWatch;
import wprebuild.app.watch.ListMyWatches;
import wprebuild.app.watch.SetEntityWatch;
import wprebuild.app.watch.WatchNamedEntities;
import wprebuild.app.web.openapi.WatchSchemas.EntityWatchResponse;
import wprebuild.app.web.openapi.WatchSchemas.SetEntityWatchRequest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Entity watch REST API (P6-86 / BS-21). Always uses the authenticated user; a forged userId in the
 * body is ignored. Permission is checked by {@link CommandBus}.
 *
 * <p>GateGuard facts: called by WatchApiTest and OpenApiResponseSchemasTest; Glob found none; no
 * data files; user asked {@code 完成下一个任务卡}.
 */
@RestController
@RequestMapping("/api/projects/{projectId}/watches")
@Tag(name = "Watches")
public class WatchController {

    private final CommandBus bus;

    public WatchController(CommandBus bus) {
        this.bus = Objects.requireNonNull(bus, "bus");
    }

    @Operation(summary = "List the current user's entity watches", operationId = "listMyWatches")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = EntityWatchResponse.class))))
    @GetMapping
    public ResponseEntity<?> list(@PathVariable String projectId) {
        return withProject(projectId, (user, id) -> {
            List<EntityWatchResponse> watches = bus.execute(user, new ListMyWatches(id)).stream()
                    .map(WatchController::toResponse)
                    .toList();
            return ResponseEntity.ok(watches);
        });
    }

    @Operation(summary = "Get the current user's watch on one entity", operationId = "getEntityWatch")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = EntityWatchResponse.class)))
    @GetMapping("/entity")
    public ResponseEntity<?> get(
            @PathVariable String projectId,
            @RequestParam("entity") String entity,
            @RequestParam("entityType") String entityType) {
        return withProject(projectId, (user, id) -> {
            EntityWatchItem item = bus.execute(user, new GetEntityWatch(id, entity, entityType));
            return ResponseEntity.ok(toResponse(item));
        });
    }

    @Operation(
            summary = "Set or clear the current user's watch on one entity",
            operationId = "setEntityWatch",
            requestBody =
                    @io.swagger.v3.oas.annotations.parameters.RequestBody(
                            required = true,
                            content =
                                    @Content(
                                            mediaType = "application/json",
                                            schema = @Schema(implementation = SetEntityWatchRequest.class))))
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = EntityWatchResponse.class)))
    @PutMapping(path = "/entity", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> set(@PathVariable String projectId, @RequestBody SetEntityWatchRequest body) {
        return withProject(projectId, (user, id) -> {
            if (body == null) {
                return invalid("request body is required");
            }
            EntityWatchItem item = bus.execute(
                    user,
                    new SetEntityWatch(
                            id, body.entity(), body.entityType(), WatchNamedEntities.parseWatchType(body.watchType())));
            return ResponseEntity.ok(toResponse(item));
        });
    }

    private static EntityWatchResponse toResponse(EntityWatchItem item) {
        return new EntityWatchResponse(
                item.entityIri(),
                item.entityType(),
                item.watchType() == null ? null : item.watchType().name(),
                item.displayName());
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
