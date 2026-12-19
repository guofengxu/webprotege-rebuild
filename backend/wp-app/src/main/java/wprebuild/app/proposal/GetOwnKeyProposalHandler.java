package wprebuild.app.proposal;

import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link GetOwnKeyProposal}.
 *
 * <p>GateGuard facts: registered by CommandBus; reads change_proposal; user asked 完成任务卡 P8-05.
 */
@Component
class GetOwnKeyProposalHandler implements CommandHandler<GetOwnKeyProposal, OwnKeyProposal> {

    private final ChangeProposalRepository proposals;

    GetOwnKeyProposalHandler(ChangeProposalRepository proposals) {
        this.proposals = Objects.requireNonNull(proposals, "proposals");
    }

    @Override
    public Class<GetOwnKeyProposal> commandType() {
        return GetOwnKeyProposal.class;
    }

    @Override
    public Optional<ProjectId> project(GetOwnKeyProposal command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(GetOwnKeyProposal command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public OwnKeyProposal handle(GetOwnKeyProposal command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        ChangeProposal row = proposals
                .findOwnKey(command.projectId(), command.proposalId(), context.user(), command.apiKeyId())
                .orElseThrow(ProposalConflicts::missing);
        return OwnKeyProposal.from(row);
    }
}
