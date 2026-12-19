package wprebuild.app.proposal;

import java.util.Objects;
import java.util.UUID;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Withdraws the caller's own pending proposal. Requires {@code VIEW_PROJECT}; the handler checks
 * authorship.
 *
 * <p>GateGuard facts: called by {@code ProposalController}, {@code WithdrawChangeProposalHandler};
 * Glob found none; no data files; user asked 完成任务卡 P8-04-proposal-lifecycle.
 */
public record WithdrawChangeProposal(ProjectId projectId, UUID proposalId) implements Command<Void> {

    public WithdrawChangeProposal {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
    }
}
