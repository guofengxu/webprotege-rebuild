package wprebuild.app.proposal;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.app.shared.ConflictException;
import wprebuild.kernel.id.ProjectId;

/** Inserts a pending proposal. Does not log arguments or API key material. */
@Component
class CreateChangeProposalHandler implements CommandHandler<CreateChangeProposal, ChangeProposal> {

    private static final Logger log = LoggerFactory.getLogger(CreateChangeProposalHandler.class);

    static final String PROPOSAL_PENDING_LIMIT = "PROPOSAL_PENDING_LIMIT";

    private final ChangeProposalRepository proposals;
    private final ProposalProperties properties;
    private final JsonMapper json;

    CreateChangeProposalHandler(ChangeProposalRepository proposals, ProposalProperties properties, JsonMapper json) {
        this.proposals = Objects.requireNonNull(proposals, "proposals");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.json = Objects.requireNonNull(json, "json");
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
        ProposalTextPolicy.requireAllowed(
                command.arguments(), command.description(), properties.maxArgumentBytes(), json);
        if (proposals.countCreatedSince(context.user(), Duration.ofMinutes(1)) >= properties.ratePerMinute()) {
            throw new ProposalRateLimitedException();
        }
        if (proposals.countPendingUnexpired(context.user(), command.projectId()) >= properties.maxPending()) {
            throw new ConflictException(PROPOSAL_PENDING_LIMIT, "pending proposal limit exceeded");
        }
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
