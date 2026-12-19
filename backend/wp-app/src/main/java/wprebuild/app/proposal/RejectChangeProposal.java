package wprebuild.app.proposal;

import java.util.Objects;
import java.util.UUID;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Rejects a pending, unexpired proposal. Requires {@code VIEW_PROJECT} and {@code EDIT_ONTOLOGY}.
 *
 * <p>GateGuard facts: called by {@code ProposalController}, {@code RejectChangeProposalHandler};
 * Glob found none; no data files; user asked 完成任务卡 P8-04-proposal-lifecycle.
 */
public record RejectChangeProposal(ProjectId projectId, UUID proposalId) implements Command<Void> {

    public RejectChangeProposal {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
    }
}
