package wprebuild.app.proposal;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import wprebuild.kernel.id.UserId;

/**
 * Detail view of a change proposal, including stored arguments and the agent description.
 *
 * <p>GateGuard facts: called by {@code GetChangeProposalHandler}, {@code ProposalController}; Glob
 * found none; no data files; user asked 完成任务卡 P8-04-proposal-lifecycle.
 */
public record ChangeProposalDetail(
        UUID proposalId,
        String tool,
        String summary,
        ProposalState state,
        String proposerId,
        long baseRevision,
        Instant createdAt,
        Instant expiresAt,
        String decidedBy,
        Instant decidedAt,
        Long revNo,
        String failureCode,
        boolean keyRevoked,
        String apiKeyName,
        JsonNode arguments,
        String description) {

    public ChangeProposalDetail {
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(proposerId, "proposer id");
        Objects.requireNonNull(createdAt, "created at");
        Objects.requireNonNull(expiresAt, "expires at");
        Objects.requireNonNull(arguments, "arguments");
        Objects.requireNonNull(description, "description");
    }

    static ChangeProposalDetail from(ChangeProposal row, UserId viewer, Map<UUID, String> keyNames) {
        ChangeProposalItem item = ChangeProposalItem.from(row, viewer, keyNames);
        return new ChangeProposalDetail(
                item.proposalId(),
                item.tool(),
                item.summary(),
                item.state(),
                item.proposerId(),
                item.baseRevision(),
                item.createdAt(),
                item.expiresAt(),
                item.decidedBy(),
                item.decidedAt(),
                item.revNo(),
                item.failureCode(),
                item.keyRevoked(),
                item.apiKeyName(),
                row.arguments(),
                row.description());
    }
}
