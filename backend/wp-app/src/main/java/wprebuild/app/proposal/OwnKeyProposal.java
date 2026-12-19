package wprebuild.app.proposal;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * MCP-facing view of a proposal created with the caller's current API key. Omits arguments and
 * description.
 *
 * <p>GateGuard facts: called by {@code ListOwnKeyProposalsHandler}, {@code GetOwnKeyProposalHandler},
 * {@code ProposalTools}; Glob found none; no data files; user asked 完成任务卡 P8-05.
 */
public record OwnKeyProposal(
        UUID proposalId,
        String tool,
        String summary,
        ProposalState state,
        Long revNo,
        String failureCode,
        Instant createdAt,
        Instant expiresAt) {

    public OwnKeyProposal {
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "created at");
        Objects.requireNonNull(expiresAt, "expires at");
    }

    static OwnKeyProposal from(ChangeProposal row) {
        Objects.requireNonNull(row, "row");
        return new OwnKeyProposal(
                row.proposalId(),
                row.tool(),
                row.summary(),
                row.state(),
                row.revNo(),
                row.failureCode(),
                row.createdAt(),
                row.expiresAt());
    }
}
