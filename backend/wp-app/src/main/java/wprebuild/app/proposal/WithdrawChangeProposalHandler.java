package wprebuild.app.proposal;

import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.app.shared.PermissionDeniedException;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link WithdrawChangeProposal}.
 *
 * <p>GateGuard facts: registered by CommandBus; updates change_proposal; user asked 完成任务卡
 * P8-04-proposal-lifecycle.
 */
@Component
class WithdrawChangeProposalHandler implements CommandHandler<WithdrawChangeProposal, Void> {

    private static final Logger log = LoggerFactory.getLogger(WithdrawChangeProposalHandler.class);

    private final ChangeProposalRepository proposals;

    WithdrawChangeProposalHandler(ChangeProposalRepository proposals) {
        this.proposals = Objects.requireNonNull(proposals, "proposals");
    }

    @Override
    public Class<WithdrawChangeProposal> commandType() {
        return WithdrawChangeProposal.class;
    }

    @Override
    public Optional<ProjectId> project(WithdrawChangeProposal command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(WithdrawChangeProposal command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public Void handle(WithdrawChangeProposal command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        ChangeProposal proposal =
                proposals.find(command.projectId(), command.proposalId()).orElseThrow(ProposalConflicts::missing);
        if (!proposal.proposerId().equals(context.user())) {
            throw new PermissionDeniedException("permission denied");
        }
        if (!proposals.withdraw(command.projectId(), command.proposalId(), context.user())) {
            throw ProposalConflicts.pendingFailed(
                    proposals.find(command.projectId(), command.proposalId()).orElseThrow(ProposalConflicts::missing));
        }
        log.info(
                "withdrew change proposal {} for project {} by {}",
                command.proposalId(),
                command.projectId(),
                context.user().value());
        return null;
    }
}
