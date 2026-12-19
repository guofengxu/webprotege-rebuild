package wprebuild.app.proposal;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/** One {@code change_proposal} row. {@code arguments} is the canonical command JSON without {@code projectId}. */
public record ChangeProposal(
        UUID proposalId,
        ProjectId projectId,
        UserId proposerId,
        UUID apiKeyId,
        String tool,
        JsonNode arguments,
        String summary,
        String description,
        long baseRevision,
        ProposalStatus status,
        ProposalState state,
        Instant createdAt,
        Instant expiresAt,
        Instant claimedAt,
        UserId decidedBy,
        Instant decidedAt,
        Long revNo,
        String failureCode) {

    public ChangeProposal {
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposerId, "proposer id");
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(arguments, "arguments");
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "created at");
        Objects.requireNonNull(expiresAt, "expires at");
        if (tool.isBlank()) {
            throw new IllegalArgumentException("tool must not be blank");
        }
    }
}
