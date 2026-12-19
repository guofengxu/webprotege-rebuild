package wprebuild.app.proposal;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link RejectChangeProposal}.
 *
 * <p>GateGuard facts: registered by CommandBus; updates change_proposal; user asked 完成任务卡
 * P8-04-proposal-lifecycle.
 */
@Component
class RejectChangeProposalHandler implements CommandHandler<RejectChangeProposal, Void> {

    private static final Logger log = LoggerFactory.getLogger(RejectChangeProposalHandler.class);

    private final ChangeProposalRepository proposals;

    RejectChangeProposalHandler(ChangeProposalRepository proposals) {
        this.proposals = Objects.requireNonNull(proposals, "proposals");
    }

    @Override
    public Class<RejectChangeProposal> commandType() {
        return RejectChangeProposal.class;
    }

    @Override
    public Optional<ProjectId> project(RejectChangeProposal command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(RejectChangeProposal command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public Set<Action> requiredActions(RejectChangeProposal command) {
        Objects.requireNonNull(command, "command");
        return Set.of(Action.VIEW_PROJECT, Action.EDIT_ONTOLOGY);
    }

    @Override
    public Void handle(RejectChangeProposal command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        proposals.find(command.projectId(), command.proposalId()).orElseThrow(ProposalConflicts::missing);
        if (!proposals.reject(command.projectId(), command.proposalId(), context.user())) {
            throw ProposalConflicts.pendingFailed(
                    proposals.find(command.projectId(), command.proposalId()).orElseThrow(ProposalConflicts::missing));
        }
        log.info(
                "rejected change proposal {} for project {} by {}",
                command.proposalId(),
                command.projectId(),
                context.user().value());
        return null;
    }
}
