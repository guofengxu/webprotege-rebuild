package wprebuild.app.proposal;

/** Stored states of {@code change_proposal.status} (ADR-015). Read-out EXPIRED / UNKNOWN are not stored. */
public enum ProposalStatus {
    PENDING,
    EXECUTING,
    APPLIED,
    FAILED,
    REJECTED
}
