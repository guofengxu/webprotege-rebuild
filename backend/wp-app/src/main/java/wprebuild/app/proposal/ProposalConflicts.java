package wprebuild.app.proposal;

import wprebuild.app.shared.ConflictException;
import wprebuild.app.shared.NotFoundException;

/**
 * Shared 404 / 409 outcomes for proposal lifecycle commands.
 *
 * <p>GateGuard facts: called by reject/withdraw/resolve/get handlers; Glob found none; no data
 * files; user asked 完成任务卡 P8-04-proposal-lifecycle.
 */
final class ProposalConflicts {

    static final String PROPOSAL_EXPIRED = "PROPOSAL_EXPIRED";

    static final String PROPOSAL_NOT_PENDING = "PROPOSAL_NOT_PENDING";

    static final String PROPOSAL_NOT_UNKNOWN = "PROPOSAL_NOT_UNKNOWN";

    private ProposalConflicts() {}

    static NotFoundException missing() {
        return new NotFoundException("proposal not found");
    }

    static ConflictException pendingFailed(ChangeProposal current) {
        if (current.state() == ProposalState.EXPIRED) {
            return new ConflictException(PROPOSAL_EXPIRED, "proposal has expired");
        }
        return new ConflictException(PROPOSAL_NOT_PENDING, "proposal is not pending");
    }

    static ConflictException notUnknown() {
        return new ConflictException(PROPOSAL_NOT_UNKNOWN, "proposal is not unknown");
    }
}
