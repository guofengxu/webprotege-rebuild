package wprebuild.app.proposal;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link ListOwnKeyProposals}.
 *
 * <p>GateGuard facts: registered by CommandBus; reads change_proposal; user asked 完成任务卡 P8-05.
 */
@Component
class ListOwnKeyProposalsHandler implements CommandHandler<ListOwnKeyProposals, List<OwnKeyProposal>> {

    private final ChangeProposalRepository proposals;

    ListOwnKeyProposalsHandler(ChangeProposalRepository proposals) {
        this.proposals = Objects.requireNonNull(proposals, "proposals");
    }

    @Override
    public Class<ListOwnKeyProposals> commandType() {
        return ListOwnKeyProposals.class;
    }

    @Override
    public Optional<ProjectId> project(ListOwnKeyProposals command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(ListOwnKeyProposals command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public List<OwnKeyProposal> handle(ListOwnKeyProposals command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        return proposals
                .listOwnKey(
                        command.projectId(),
                        context.user(),
                        command.apiKeyId(),
                        command.state(),
                        ListOwnKeyProposals.MAX_SIZE)
                .stream()
                .map(OwnKeyProposal::from)
                .toList();
    }
}
