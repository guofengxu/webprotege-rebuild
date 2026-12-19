package wprebuild.app.proposal;

import java.util.List;
import java.util.Objects;

/**
 * One page of change proposals, newest first. {@code page} is zero-based.
 *
 * <p>GateGuard facts: called by {@code ListChangeProposals}, {@code ListChangeProposalsHandler},
 * {@code ProposalController}; Glob found none; no data files; user asked 完成任务卡
 * P8-04-proposal-lifecycle.
 */
public record ChangeProposalPage(List<ChangeProposalItem> proposals, int page, int size, long total) {

    public static final int MAX_SIZE = 200;

    public ChangeProposalPage {
        proposals = List.copyOf(Objects.requireNonNull(proposals, "proposals"));
        if (page < 0) {
            throw new IllegalArgumentException("page must be at least 0");
        }
        if (size < 1) {
            throw new IllegalArgumentException("size must be at least 1");
        }
        if (total < proposals.size()) {
            throw new IllegalArgumentException("total is smaller than the page");
        }
    }
}
