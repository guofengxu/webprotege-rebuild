package wprebuild.app.proposal;

import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link GetChangeProposal}.
 *
 * <p>GateGuard facts: registered by CommandBus; reads change_proposal; user asked 完成任务卡
 * P8-04-proposal-lifecycle.
 */
@Component
class GetChangeProposalHandler implements CommandHandler<GetChangeProposal, ChangeProposalDetail> {

    private final ChangeProposalRepository proposals;
    private final ChangeProposalViews views;

    GetChangeProposalHandler(ChangeProposalRepository proposals, ChangeProposalViews views) {
        this.proposals = Objects.requireNonNull(proposals, "proposals");
        this.views = Objects.requireNonNull(views, "views");
    }

    @Override
    public Class<GetChangeProposal> commandType() {
        return GetChangeProposal.class;
    }

    @Override
    public Optional<ProjectId> project(GetChangeProposal command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(GetChangeProposal command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public ChangeProposalDetail handle(GetChangeProposal command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        ChangeProposal row =
                proposals.find(command.projectId(), command.proposalId()).orElseThrow(ProposalConflicts::missing);
        return views.detail(row, context.user());
    }
}
