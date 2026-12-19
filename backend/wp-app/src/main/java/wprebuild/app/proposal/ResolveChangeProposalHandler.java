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
 * Handles {@link ResolveChangeProposal}.
 *
 * <p>GateGuard facts: registered by CommandBus; updates change_proposal; user asked 完成任务卡
 * P8-04-proposal-lifecycle.
 */
@Component
class ResolveChangeProposalHandler implements CommandHandler<ResolveChangeProposal, Void> {

    private static final Logger log = LoggerFactory.getLogger(ResolveChangeProposalHandler.class);

    private final ChangeProposalRepository proposals;

    ResolveChangeProposalHandler(ChangeProposalRepository proposals) {
        this.proposals = Objects.requireNonNull(proposals, "proposals");
    }

    @Override
    public Class<ResolveChangeProposal> commandType() {
        return ResolveChangeProposal.class;
    }

    @Override
    public Optional<ProjectId> project(ResolveChangeProposal command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(ResolveChangeProposal command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public Set<Action> requiredActions(ResolveChangeProposal command) {
        Objects.requireNonNull(command, "command");
        return Set.of(Action.VIEW_PROJECT, Action.EDIT_ONTOLOGY);
    }

    @Override
    public Void handle(ResolveChangeProposal command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        ChangeProposal proposal =
                proposals.find(command.projectId(), command.proposalId()).orElseThrow(ProposalConflicts::missing);
        if (proposal.state() != ProposalState.UNKNOWN) {
            throw ProposalConflicts.notUnknown();
        }
        boolean updated;
        if (command.outcome() == ResolveChangeProposal.Outcome.APPLIED) {
            if (command.revision() <= proposal.baseRevision()) {
                throw new IllegalArgumentException("revision must be greater than baseRevision");
            }
            updated = proposals.resolveApplied(
                    command.projectId(), command.proposalId(), command.revision(), context.user());
        } else {
            updated = proposals.resolveAbandoned(command.projectId(), command.proposalId(), context.user());
        }
        if (!updated) {
            throw ProposalConflicts.notUnknown();
        }
        log.info(
                "resolved change proposal {} for project {} by {} outcome {}",
                command.proposalId(),
                command.projectId(),
                context.user().value(),
                command.outcome());
        return null;
    }
}
