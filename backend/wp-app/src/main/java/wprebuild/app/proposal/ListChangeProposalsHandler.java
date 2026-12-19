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
 * Handles {@link ListChangeProposals}.
 *
 * <p>GateGuard facts: registered by CommandBus; reads change_proposal; user asked 完成任务卡
 * P8-04-proposal-lifecycle.
 */
@Component
class ListChangeProposalsHandler implements CommandHandler<ListChangeProposals, ChangeProposalPage> {

    private final ChangeProposalRepository proposals;
    private final ChangeProposalViews views;

    ListChangeProposalsHandler(ChangeProposalRepository proposals, ChangeProposalViews views) {
        this.proposals = Objects.requireNonNull(proposals, "proposals");
        this.views = Objects.requireNonNull(views, "views");
    }

    @Override
    public Class<ListChangeProposals> commandType() {
        return ListChangeProposals.class;
    }

    @Override
    public Optional<ProjectId> project(ListChangeProposals command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(ListChangeProposals command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public ChangeProposalPage handle(ListChangeProposals command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        List<ChangeProposal> rows =
                proposals.list(command.projectId(), command.state(), command.page(), command.size());
        long total = proposals.count(command.projectId(), command.state());
        return views.page(rows, context.user(), command.page(), command.size(), total);
    }
}
