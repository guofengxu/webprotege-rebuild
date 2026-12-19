package wprebuild.app.proposal;

/**
 * Read-out state of a change proposal (ADR-015). {@link #EXPIRED} and {@link #UNKNOWN} are computed
 * at query time from the database clock and are not stored.
 *
 * <p>GateGuard facts: called by {@code ChangeProposal}, {@code JdbcChangeProposalRepository}, {@code
 * ListChangeProposals}, {@code ChangeProposalItem}, {@code ProposalController}; Glob found none; no
 * data files; user asked 完成任务卡 P8-04-proposal-lifecycle.
 */
public enum ProposalState {
    PENDING,
    EXECUTING,
    APPLIED,
    FAILED,
    REJECTED,
    EXPIRED,
    UNKNOWN
}
