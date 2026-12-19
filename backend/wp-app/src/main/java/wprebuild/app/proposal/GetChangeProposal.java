package wprebuild.app.proposal;

import java.util.Objects;
import java.util.UUID;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Loads one change proposal. Requires {@code VIEW_PROJECT}.
 *
 * <p>GateGuard facts: called by {@code ProposalController}, {@code GetChangeProposalHandler}; Glob
 * found none; no data files; user asked 完成任务卡 P8-04-proposal-lifecycle.
 */
public record GetChangeProposal(ProjectId projectId, UUID proposalId) implements Command<ChangeProposalDetail> {

    public GetChangeProposal {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
    }
}
