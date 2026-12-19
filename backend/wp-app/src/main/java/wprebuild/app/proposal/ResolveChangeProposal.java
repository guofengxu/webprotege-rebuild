package wprebuild.app.proposal;

import java.util.Objects;
import java.util.UUID;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Resolves an {@code UNKNOWN} proposal after a person checks the revision history. Requires
 * {@code VIEW_PROJECT} and {@code EDIT_ONTOLOGY}.
 *
 * <p>GateGuard facts: called by {@code ProposalController}, {@code ResolveChangeProposalHandler};
 * Glob found none; no data files; user asked 完成任务卡 P8-04-proposal-lifecycle.
 */
public record ResolveChangeProposal(ProjectId projectId, UUID proposalId, Outcome outcome, Long revision)
        implements Command<Void> {

    public enum Outcome {
        APPLIED,
        ABANDONED
    }

    public ResolveChangeProposal {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(outcome, "outcome");
        if (outcome == Outcome.APPLIED && revision == null) {
            throw new IllegalArgumentException("revision is required when outcome is APPLIED");
        }
        if (outcome == Outcome.APPLIED && revision < 1) {
            throw new IllegalArgumentException("revision must be at least 1");
        }
    }
}
