package wprebuild.app.proposal;

/**
 * The proposer created too many proposals in the rate window (ADR-015).
 *
 * <p>GateGuard facts: called by {@code CreateChangeProposalHandler}, {@code McpToolErrors},
 * {@code ProposalLimitsTest}; Glob found none; no data files; user asked 完成任务卡 P8-05.
 */
public final class ProposalRateLimitedException extends RuntimeException {

    public static final String CODE = "PROPOSAL_RATE_LIMITED";

    public ProposalRateLimitedException() {
        super("proposal rate limit exceeded");
    }

    public String code() {
        return CODE;
    }
}
