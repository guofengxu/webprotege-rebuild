package wprebuild.app.proposal;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import wprebuild.kernel.id.UserId;

/**
 * List-row view of a change proposal. {@code apiKeyName} is present only for the proposer.
 *
 * <p>GateGuard facts: called by {@code ListChangeProposalsHandler}, {@code ChangeProposalPage},
 * {@code ChangeProposalDetail}, {@code ProposalController}; Glob found none; no data files; user
 * asked 完成任务卡 P8-04-proposal-lifecycle.
 */
public record ChangeProposalItem(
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
        String apiKeyName) {

    public ChangeProposalItem {
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(proposerId, "proposer id");
        Objects.requireNonNull(createdAt, "created at");
        Objects.requireNonNull(expiresAt, "expires at");
    }

    static ChangeProposalItem from(ChangeProposal row, UserId viewer, Map<UUID, String> keyNames) {
        Objects.requireNonNull(row, "row");
        Objects.requireNonNull(viewer, "viewer");
        Objects.requireNonNull(keyNames, "key names");
        UUID keyId = row.apiKeyId();
        boolean revoked = keyId == null || !keyNames.containsKey(keyId);
        String name = revoked || !row.proposerId().equals(viewer) ? null : keyNames.get(keyId);
        UserId decided = row.decidedBy();
        return new ChangeProposalItem(
                row.proposalId(),
                row.tool(),
                row.summary(),
                row.state(),
                row.proposerId().value(),
                row.baseRevision(),
                row.createdAt(),
                row.expiresAt(),
                decided == null ? null : decided.value(),
                row.decidedAt(),
                row.revNo(),
                row.failureCode(),
                revoked,
                name);
    }
}
