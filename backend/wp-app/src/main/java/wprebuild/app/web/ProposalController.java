package wprebuild.app.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import wprebuild.app.bus.CommandBus;
import wprebuild.app.ontology.ListRevisions;
import wprebuild.app.proposal.ApproveChangeProposal;
import wprebuild.app.proposal.ChangeProposalDetail;
import wprebuild.app.proposal.ChangeProposalPage;
import wprebuild.app.proposal.GetChangeProposal;
import wprebuild.app.proposal.ListChangeProposals;
import wprebuild.app.proposal.ProposalState;
import wprebuild.app.proposal.RejectChangeProposal;
import wprebuild.app.proposal.ResolveChangeProposal;
import wprebuild.app.proposal.WithdrawChangeProposal;
import wprebuild.app.revision.RevisionPage;
import wprebuild.app.shared.ConflictException;
import wprebuild.app.web.security.ApiKeyAuthenticationFilter;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * REST for MCP change-proposal lifecycle (ADR-015). Unsafe methods reject API keys before the bus.
 *
 * <p>GateGuard facts: called by McpProposalPocTest, ProposalLifecycleTest, ProposalApiKeyGuardTest,
 * ProposalKeyRevocationTest, OpenApiContractTest; Glob found this existing controller; no data
 * files; user asked 完成任务卡 P8-04-proposal-lifecycle.
 */
@RestController
@RequestMapping("/api/projects/{projectId}/proposals")
@Tag(name = "Proposals")
public class ProposalController {

    static final String API_KEY_NOT_ALLOWED = "API_KEY_NOT_ALLOWED";

    static final String PROPOSAL_VIEW_STALE = "PROPOSAL_VIEW_STALE";

    private final CommandBus bus;

    public ProposalController(CommandBus bus) {
        this.bus = Objects.requireNonNull(bus, "bus");
    }

    @Operation(summary = "List change proposals", operationId = "listChangeProposals")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ChangeProposalPage.class)))
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> list(
            @PathVariable String projectId,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "50") int size) {
        return read(projectId, (user, id) -> {
            ProposalState parsed = parseState(state);
            return ResponseEntity.ok(bus.execute(user, new ListChangeProposals(id, parsed, page, size)));
        });
    }

    @Operation(summary = "Get a change proposal", operationId = "getChangeProposal")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ChangeProposalDetail.class)))
    @ApiResponse(
            responseCode = "404",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @GetMapping(path = "/{proposalId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> get(@PathVariable String projectId, @PathVariable String proposalId) {
        return mutate(
                false,
                projectId,
                proposalId,
                (user, id, proposal) -> ResponseEntity.ok(bus.execute(user, new GetChangeProposal(id, proposal))));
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
                    "Proposal is not pending, has expired, the view is stale (code PROPOSAL_VIEW_STALE), or the proposing API key was revoked (code PROPOSAL_KEY_REVOKED)",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @PostMapping(
            path = "/{proposalId}/approve",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> approve(
            @PathVariable String projectId,
            @PathVariable String proposalId,
            @RequestBody(required = false) ApproveProposalRequest body) {
        return mutate(true, projectId, proposalId, (user, id, proposal) -> {
            if (body == null || body.expectedHead() == null) {
                return invalid("expectedHead is required");
            }
            RevisionPage revisions = bus.execute(user, new ListRevisions(id, 0, 1));
            long head = revisions.revisions().isEmpty()
                    ? 0L
                    : revisions.revisions().getFirst().revNo();
            if (head != body.expectedHead()) {
                throw new ConflictException(PROPOSAL_VIEW_STALE, "the project has changed since this view was loaded");
            }
            ApproveChangeProposal.Result result = bus.execute(user, new ApproveChangeProposal(id, proposal));
            return ResponseEntity.ok(new ApproveProposalResponse(
                    result.proposalId(), result.status().name(), result.revision()));
        });
    }

    @Operation(summary = "Reject a change proposal", operationId = "rejectChangeProposal")
    @ApiResponse(responseCode = "204")
    @ApiResponse(
            responseCode = "403",
            description = "API key not allowed (code API_KEY_NOT_ALLOWED), or the caller cannot edit the ontology",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(
            responseCode = "404",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(
            responseCode = "409",
            description = "Proposal is not pending (code PROPOSAL_NOT_PENDING) or has expired (code PROPOSAL_EXPIRED)",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @PostMapping(path = "/{proposalId}/reject")
    public ResponseEntity<?> reject(@PathVariable String projectId, @PathVariable String proposalId) {
        return mutate(true, projectId, proposalId, (user, id, proposal) -> {
            bus.execute(user, new RejectChangeProposal(id, proposal));
            return ResponseEntity.noContent().build();
        });
    }

    @Operation(summary = "Withdraw a change proposal", operationId = "withdrawChangeProposal")
    @ApiResponse(responseCode = "204")
    @ApiResponse(
            responseCode = "403",
            description = "API key not allowed (code API_KEY_NOT_ALLOWED), or the caller is not the proposer",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(
            responseCode = "404",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(
            responseCode = "409",
            description = "Proposal is not pending (code PROPOSAL_NOT_PENDING) or has expired (code PROPOSAL_EXPIRED)",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @PostMapping(path = "/{proposalId}/withdraw")
    public ResponseEntity<?> withdraw(@PathVariable String projectId, @PathVariable String proposalId) {
        return mutate(true, projectId, proposalId, (user, id, proposal) -> {
            bus.execute(user, new WithdrawChangeProposal(id, proposal));
            return ResponseEntity.noContent().build();
        });
    }

    @Operation(summary = "Resolve an unknown change proposal", operationId = "resolveChangeProposal")
    @ApiResponse(responseCode = "204")
    @ApiResponse(
            responseCode = "403",
            description = "API key not allowed (code API_KEY_NOT_ALLOWED), or the caller cannot edit the ontology",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(
            responseCode = "404",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(
            responseCode = "409",
            description = "Proposal is not unknown (code PROPOSAL_NOT_UNKNOWN)",
            content =
                    @Content(
                            mediaType = "application/problem+json",
                            schema = @Schema(implementation = ProblemDetail.class)))
    @PostMapping(path = "/{proposalId}/resolve", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> resolve(
            @PathVariable String projectId,
            @PathVariable String proposalId,
            @RequestBody(required = false) ResolveProposalRequest body) {
        return mutate(true, projectId, proposalId, (user, id, proposal) -> {
            if (body == null || body.outcome() == null || body.outcome().isBlank()) {
                return invalid("outcome is required");
            }
            ResolveChangeProposal.Outcome outcome = parseOutcome(body.outcome());
            bus.execute(user, new ResolveChangeProposal(id, proposal, outcome, body.revision()));
            return ResponseEntity.noContent().build();
        });
    }

    private ResponseEntity<?> read(String projectId, ReadAction action) {
        UserId user = currentUser(SecurityContextHolder.getContext().getAuthentication());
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

    private ResponseEntity<?> mutate(boolean rejectApiKey, String projectId, String proposalId, MutateAction action) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (rejectApiKey && ApiKeyAuthenticationFilter.isApiKeyAuthentication(authentication)) {
            ProblemDetail problem =
                    ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, "API keys cannot call proposal endpoints");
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
        try {
            return action.run(user, id, proposal);
        } catch (IllegalArgumentException ex) {
            return invalid(ex.getMessage());
        }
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

    private static ProposalState parseState(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ProposalState.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("state is not a known proposal state");
        }
    }

    private static ResolveChangeProposal.Outcome parseOutcome(String raw) {
        try {
            return ResolveChangeProposal.Outcome.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("outcome must be APPLIED or ABANDONED");
        }
    }

    private static ResponseEntity<ProblemDetail> invalid(String detail) {
        ProblemDetail problem = ApiProblems.badRequest(detail);
        problem.setProperty("code", ProblemDetailsAdvice.VALIDATION_FAILED);
        return ApiProblems.of(problem);
    }

    @Schema(
            name = "ApproveProposalRequest",
            requiredProperties = {"expectedHead"})
    public record ApproveProposalRequest(Long expectedHead) {}

    @Schema(
            name = "ResolveProposalRequest",
            requiredProperties = {"outcome"})
    public record ResolveProposalRequest(
            @Schema(allowableValues = {"APPLIED", "ABANDONED"})
            String outcome,

            Long revision) {}

    @Schema(
            name = "ApproveProposalResponse",
            requiredProperties = {"proposalId", "status", "revision"})
    public record ApproveProposalResponse(UUID proposalId, String status, long revision) {}

    @FunctionalInterface
    private interface ReadAction {
        ResponseEntity<?> run(UserId user, ProjectId projectId);
    }

    @FunctionalInterface
    private interface MutateAction {
        ResponseEntity<?> run(UserId user, ProjectId projectId, UUID proposalId);
    }
}
