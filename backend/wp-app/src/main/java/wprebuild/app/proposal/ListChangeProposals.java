package wprebuild.app.proposal;

import java.util.Objects;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Lists change proposals for a project, newest first. Requires {@code VIEW_PROJECT}.
 *
 * <p>GateGuard facts: called by {@code ProposalController}, {@code ListChangeProposalsHandler};
 * Glob found none; no data files; user asked 完成任务卡 P8-04-proposal-lifecycle.
 */
public record ListChangeProposals(ProjectId projectId, ProposalState state, int page, int size)
        implements Command<ChangeProposalPage> {

    public ListChangeProposals {
        Objects.requireNonNull(projectId, "project id");
        if (page < 0) {
            throw new IllegalArgumentException("page must be at least 0");
        }
        if (size < 1 || size > ChangeProposalPage.MAX_SIZE) {
            throw new IllegalArgumentException("size must be from 1 to " + ChangeProposalPage.MAX_SIZE);
        }
    }
}
