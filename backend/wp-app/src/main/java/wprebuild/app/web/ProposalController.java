package wprebuild.app.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import wprebuild.app.bus.CommandBus;
import wprebuild.app.proposal.ApproveChangeProposal;
import wprebuild.app.web.security.ApiKeyAuthenticationFilter;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/** REST for MCP change-proposal approval (ADR-015). API keys are rejected before the command bus. */
@RestController
@RequestMapping("/api/projects/{projectId}/proposals")
@Tag(name = "Proposals")
public class ProposalController {

    static final String API_KEY_NOT_ALLOWED = "API_KEY_NOT_ALLOWED";

    private final CommandBus bus;

    public ProposalController(CommandBus bus) {
        this.bus = Objects.requireNonNull(bus, "bus");
    }

    @Operation(summary = "Approve a change proposal", operationId = "approveChangeProposal")
    @ApiResponse(
            responseCode = "200",
            description = "Proposal applied",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApproveProposalResponse.class)))
    @ApiResponse(
            responseCode = "403",
            description =
                    "API key not allowed (code API_KEY_NOT_ALLOWED), or the caller lacks the original command's permission",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(
            responseCode = "404",
            description = "Proposal not found in this project",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(
            responseCode = "409",
            description =
                    "Proposal is not pending, has expired, or the proposing API key was revoked (code PROPOSAL_KEY_REVOKED)",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @PostMapping(path = "/{proposalId}/approve", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> approve(@PathVariable String projectId, @PathVariable String proposalId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (ApiKeyAuthenticationFilter.isApiKeyAuthentication(authentication)) {
            ProblemDetail problem =
                    ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, "API keys cannot approve proposals");
            problem.setProperty("code", API_KEY_NOT_ALLOWED);
            return ApiProblems.of(problem);
        }
        UserId user = currentUser(authentication);
        if (user == null) {
            return ApiProblems.of(ApiProblems.authenticationRequired());
        }
        final ProjectId id;
        final UUID proposal;
        try {
            id = ProjectId.of(projectId);
            proposal = UUID.fromString(proposalId);
        } catch (IllegalArgumentException ex) {
            return invalid("project id or proposal id is not a UUID");
        }
        ApproveChangeProposal.Result result = bus.execute(user, new ApproveChangeProposal(id, proposal));
        return ResponseEntity.ok(
                new ApproveProposalResponse(result.proposalId(), result.status().name(), result.revision()));
    }

    private static UserId currentUser(Authentication authentication) {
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

    private static ResponseEntity<ProblemDetail> invalid(String detail) {
        ProblemDetail problem = ApiProblems.badRequest(detail);
        problem.setProperty("code", ProblemDetailsAdvice.VALIDATION_FAILED);
        return ApiProblems.of(problem);
    }

    @Schema(
            name = "ApproveProposalResponse",
            requiredProperties = {"proposalId", "status", "revision"})
    public record ApproveProposalResponse(UUID proposalId, String status, long revision) {}
}
