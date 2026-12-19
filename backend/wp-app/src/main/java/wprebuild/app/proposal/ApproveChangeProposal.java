package wprebuild.app.proposal;

import java.util.Objects;
import java.util.UUID;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/** Approves a pending proposal and executes its original command as the approver. */
public record ApproveChangeProposal(ProjectId projectId, UUID proposalId)
        implements Command<ApproveChangeProposal.Result> {

    public ApproveChangeProposal {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
    }

    public record Result(UUID proposalId, ProposalStatus status, long revision) {

        public Result {
            Objects.requireNonNull(proposalId, "proposal id");
            Objects.requireNonNull(status, "status");
        }
    }
}
