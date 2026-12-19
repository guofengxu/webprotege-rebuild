package wprebuild.app.proposal;

import java.util.Objects;
import java.util.UUID;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Loads one proposal created by the caller with a given API key. Requires {@code VIEW_PROJECT}.
 *
 * <p>GateGuard facts: called by {@code ProposalTools}, {@code GetOwnKeyProposalHandler}; Glob found
 * none; no data files; user asked 完成任务卡 P8-05.
 */
public record GetOwnKeyProposal(ProjectId projectId, UUID proposalId, UUID apiKeyId)
        implements Command<OwnKeyProposal> {

    public GetOwnKeyProposal {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(apiKeyId, "api key id");
    }
}
