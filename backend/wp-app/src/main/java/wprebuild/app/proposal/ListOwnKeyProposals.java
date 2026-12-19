package wprebuild.app.proposal;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Lists the caller's proposals created with a given API key. Requires {@code VIEW_PROJECT}.
 *
 * <p>GateGuard facts: called by {@code ProposalTools}, {@code ListOwnKeyProposalsHandler}; Glob found
 * none; no data files; user asked 完成任务卡 P8-05.
 */
public record ListOwnKeyProposals(ProjectId projectId, UUID apiKeyId, ProposalState state)
        implements Command<List<OwnKeyProposal>> {

    public static final int MAX_SIZE = 50;

    public ListOwnKeyProposals {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(apiKeyId, "api key id");
    }
}
