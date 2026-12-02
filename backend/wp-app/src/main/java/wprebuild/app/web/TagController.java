package wprebuild.app.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.bus.CommandBus;
import wprebuild.app.tag.EntityTagView;
import wprebuild.app.tag.GetEntityTags;
import wprebuild.app.tag.GetProjectTags;
import wprebuild.app.tag.ProjectTag;
import wprebuild.app.tag.ProjectTagDraft;
import wprebuild.app.tag.SetProjectTags;
import wprebuild.app.tag.UpdateEntityTags;
import wprebuild.app.web.openapi.TagSchemas.EntityTagsResponse;
import wprebuild.app.web.openapi.TagSchemas.ProjectTagResponse;
import wprebuild.app.web.openapi.TagSchemas.SetProjectTagRequest;
import wprebuild.app.web.openapi.TagSchemas.UpdateEntityTagsRequest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Project tag catalogue and explicit entity tag REST API (P6-94 / BS-23). Permission is checked by
 * {@link CommandBus}.
 *
 * <p>GateGuard facts: called by TagApiTest and OpenApiResponseSchemasTest; Glob found none; no data
 * files; user asked {@code 完成下一个任务卡}.
 */
@RestController
@RequestMapping("/api/projects/{projectId}/tags")
@Tag(name = "Tags")
public class TagController {

    private final CommandBus bus;
    private final JsonMapper json;

    public TagController(CommandBus bus, JsonMapper json) {
        this.bus = Objects.requireNonNull(bus, "bus");
        this.json = Objects.requireNonNull(json, "json");
    }

    @Operation(summary = "List the project tag catalogue", operationId = "getProjectTags")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = ProjectTagResponse.class))))
    @GetMapping
    public ResponseEntity<?> list(@PathVariable String projectId) {
        return withProject(
                projectId,
                (user, id) -> ResponseEntity.ok(bus.execute(user, new GetProjectTags(id)).stream()
                        .map(this::toResponse)
                        .toList()));
    }

    @Operation(
            summary = "Replace the project tag catalogue",
            operationId = "setProjectTags",
            requestBody =
                    @io.swagger.v3.oas.annotations.parameters.RequestBody(
                            required = true,
                            content =
                                    @Content(
                                            mediaType = "application/json",
                                            array =
                                                    @ArraySchema(
                                                            schema =
                                                                    @Schema(
                                                                            implementation =
                                                                                    SetProjectTagRequest.class)))))
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = ProjectTagResponse.class))))
    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> replace(@PathVariable String projectId, @RequestBody List<SetProjectTagRequest> body) {
        return withProject(projectId, (user, id) -> {
            if (body == null) {
                return invalid("request body is required");
            }
            List<ProjectTagDraft> drafts = body.stream().map(this::toDraft).toList();
            List<ProjectTagResponse> tags = bus.execute(user, new SetProjectTags(id, drafts)).stream()
                    .map(this::toResponse)
                    .toList();
            return ResponseEntity.ok(tags);
        });
    }

    @Operation(summary = "Get explicit tags on one entity", operationId = "getEntityTags")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = EntityTagsResponse.class)))
    @GetMapping("/entity")
    public ResponseEntity<?> getEntity(
            @PathVariable String projectId,
            @RequestParam("entity") String entity,
            @RequestParam("entityType") String entityType) {
        return withProject(projectId, (user, id) -> {
            EntityTagView view = bus.execute(user, new GetEntityTags(id, entity, entityType));
            return ResponseEntity.ok(toEntityResponse(view));
        });
    }

    @Operation(
            summary = "Update explicit tags on one entity by from/to diff",
            operationId = "updateEntityTags",
            requestBody =
                    @io.swagger.v3.oas.annotations.parameters.RequestBody(
                            required = true,
                            content =
                                    @Content(
                                            mediaType = "application/json",
                                            schema = @Schema(implementation = UpdateEntityTagsRequest.class))))
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = EntityTagsResponse.class)))
    @PutMapping(path = "/entity", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateEntity(@PathVariable String projectId, @RequestBody UpdateEntityTagsRequest body) {
        return withProject(projectId, (user, id) -> {
            if (body == null) {
                return invalid("request body is required");
            }
            EntityTagView view = bus.execute(
                    user, new UpdateEntityTags(id, body.entity(), body.entityType(), ids(body.from()), ids(body.to())));
            return ResponseEntity.ok(toEntityResponse(view));
        });
    }

    private ProjectTagDraft toDraft(SetProjectTagRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("tag entry is required");
        }
        return new ProjectTagDraft(
                request.tagId(),
                request.label(),
                request.description(),
                request.color(),
                request.backgroundColor(),
                criteriaJson(request.criteria()));
    }

    private EntityTagsResponse toEntityResponse(EntityTagView view) {
        return new EntityTagsResponse(
                view.entityIri(),
                view.entityType(),
                view.tags().stream().map(this::toResponse).toList());
    }

    private ProjectTagResponse toResponse(ProjectTag tag) {
        return new ProjectTagResponse(
                tag.tagId(),
                tag.label(),
                tag.description(),
                tag.color(),
                tag.backgroundColor(),
                criteriaNode(tag.criteriaJson()));
    }

    private String criteriaJson(JsonNode criteria) {
        if (criteria == null || criteria.isNull() || criteria.isMissingNode()) {
            return "[]";
        }
        return json.writeValueAsString(criteria);
    }

    private JsonNode criteriaNode(String raw) {
        if (raw == null || raw.isBlank()) {
            return json.readTree("[]");
        }
        return json.readTree(raw);
    }

    private static Set<UUID> ids(List<UUID> values) {
        if (values == null) {
            throw new IllegalArgumentException("from and to tag id lists are required");
        }
        return new HashSet<>(values);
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
