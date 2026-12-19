package wprebuild.app.proposal;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/** Inserts a pending proposal. Does not log arguments or API key material. */
@Component
class CreateChangeProposalHandler implements CommandHandler<CreateChangeProposal, ChangeProposal> {

    private static final Logger log = LoggerFactory.getLogger(CreateChangeProposalHandler.class);

    private final ChangeProposalRepository proposals;
    private final ProposalProperties properties;

    CreateChangeProposalHandler(ChangeProposalRepository proposals, ProposalProperties properties) {
        this.proposals = Objects.requireNonNull(proposals, "proposals");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    @Override
    public Class<CreateChangeProposal> commandType() {
        return CreateChangeProposal.class;
    }

    @Override
    public Optional<ProjectId> project(CreateChangeProposal command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(CreateChangeProposal command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public ChangeProposal handle(CreateChangeProposal command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        UUID proposalId = UUID.randomUUID();
        ChangeProposal stored = proposals.insert(
                proposalId,
                command.projectId(),
                context.user(),
                command.apiKeyId(),
                command.tool(),
                command.arguments(),
                command.summary(),
                command.description(),
                command.baseRevision(),
                properties.ttl());
        log.info(
                "created change proposal {} for project {} by {} tool {}",
                stored.proposalId(),
                stored.projectId(),
                stored.proposerId().value(),
                stored.tool());
        return stored;
    }
}
