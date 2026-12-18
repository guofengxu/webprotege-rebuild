package wprebuild.app.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Objects;
import org.semanticweb.owlapi.model.IRI;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import wprebuild.app.bus.CommandBus;
import wprebuild.app.ontology.CheckManchesterFrame;
import wprebuild.app.ontology.CheckManchesterFrameRequest;
import wprebuild.app.ontology.CheckManchesterFrameResult;
import wprebuild.app.ontology.EntityActions;
import wprebuild.app.ontology.GetManchesterFrame;
import wprebuild.app.ontology.ManchesterFrameResult;
import wprebuild.app.ontology.UpdateManchesterFrame;
import wprebuild.app.ontology.UpdateManchesterFrameRequest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Manchester Frame read, check, and save API (P7-05 / P7-06 / BS-25 / BS-27 / BS-28). Permission is
 * checked by {@link CommandBus}.
 *
 * <p>GateGuard facts: called by BS25_ManchesterFrameReadApiTest and BS27_ManchesterFrameCheckApiTest;
 * Glob found ProjectController frame routes only; no data files; user asked
 * {@code 完成P7-05-manchester-frame-read-api}.
 */
@RestController
@RequestMapping("/api/projects")
@Tag(name = "Projects")
public class ManchesterFrameController {

    private final CommandBus bus;

    public ManchesterFrameController(CommandBus bus) {
        this.bus = Objects.requireNonNull(bus, "bus");
    }

    @Operation(summary = "Read an entity Manchester Frame", operationId = "getManchesterFrame")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ManchesterFrameResult.class)))
    @GetMapping("/{id}/frames/manchester")
    public ResponseEntity<?> get(
            @PathVariable String id, @RequestParam("type") String type, @RequestParam("iri") String iri) {
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(bus.execute(
                        user, new GetManchesterFrame(projectId, EntityActions.parse(type), entityIri(iri)))));
    }

    @Operation(summary = "Check edited Manchester Frame text", operationId = "checkManchesterFrame")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CheckManchesterFrameResult.class)))
    @PostMapping(path = "/{id}/frames/manchester/check", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> check(
            @PathVariable String id,
            @RequestParam("type") String type,
            @RequestParam("iri") String iri,
            @RequestBody CheckManchesterFrameRequest body) {
        return withProject(id, (user, projectId) -> {
            if (body == null || body.to() == null) {
                return invalid("to is required");
            }
            if (body.to().length() > CheckManchesterFrame.MAX_TO_CHARS) {
                return invalid("to exceeds " + CheckManchesterFrame.MAX_TO_CHARS + " characters");
            }
            return ResponseEntity.ok(bus.execute(
                    user,
                    new CheckManchesterFrame(
                            projectId,
                            EntityActions.parse(type),
                            entityIri(iri),
                            body.to(),
                            body.freshEntities(),
                            body.lang())));
        });
    }

    @Operation(summary = "Save an entity Manchester Frame", operationId = "updateManchesterFrame")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ManchesterFrameResult.class)))
    @PutMapping(path = "/{id}/frames/manchester", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> update(
            @PathVariable String id,
            @RequestParam("type") String type,
            @RequestParam("iri") String iri,
            @RequestBody UpdateManchesterFrameRequest body) {
        return withProject(id, (user, projectId) -> {
            if (body == null || body.from() == null || body.to() == null) {
                return invalid("from and to are required");
            }
            if (body.from().length() > UpdateManchesterFrame.MAX_FRAME_CHARS) {
                return invalid("from exceeds " + UpdateManchesterFrame.MAX_FRAME_CHARS + " characters");
            }
            if (body.to().length() > UpdateManchesterFrame.MAX_FRAME_CHARS) {
                return invalid("to exceeds " + UpdateManchesterFrame.MAX_FRAME_CHARS + " characters");
            }
            if (body.message() != null && body.message().length() > UpdateManchesterFrame.MAX_MESSAGE_CHARS) {
                return invalid("message exceeds " + UpdateManchesterFrame.MAX_MESSAGE_CHARS + " characters");
            }
            return ResponseEntity.ok(bus.execute(
                    user,
                    new UpdateManchesterFrame(
                            projectId,
                            EntityActions.parse(type),
                            entityIri(iri),
                            body.from(),
                            body.to(),
                            body.freshEntities(),
                            body.message(),
                            body.lang())));
        });
    }

    private ResponseEntity<?> withProject(String id, ProjectAction action) {
        UserId user = currentUser();
        if (user == null) {
            return ApiProblems.of(ApiProblems.authenticationRequired());
        }
        final ProjectId projectId;
        try {
            projectId = ProjectId.of(id);
        } catch (IllegalArgumentException ex) {
            return invalid("project id is not a UUID");
        }
        try {
            return action.run(user, projectId);
        } catch (IllegalArgumentException ex) {
            return invalid(ex.getMessage());
        }
    }

    private static IRI entityIri(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("IRI is required");
        }
        IRI iri = IRI.create(raw.strip());
        if (!iri.isAbsolute()) {
            throw new IllegalArgumentException("IRI must be absolute");
        }
        return iri;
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
