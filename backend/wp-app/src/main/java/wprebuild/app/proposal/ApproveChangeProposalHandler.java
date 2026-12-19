package wprebuild.app.proposal;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import wprebuild.app.access.Action;
import wprebuild.app.access.ApiKeyService;
import wprebuild.app.bus.Command;
import wprebuild.app.bus.CommandBus;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.app.bus.CommandOrigin;
import wprebuild.app.shared.ConflictException;
import wprebuild.app.shared.NotFoundException;
import wprebuild.app.shared.PermissionDeniedException;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.iri.CreatePermissionDeniedException;
import wprebuild.kernel.revision.ConcurrentAppendException;

/**
 * Claims, executes, and writes back a proposal without an outer transaction (ADR-015 §2). Nested
 * {@link CommandBus#execute} must not see an active transaction.
 */
@Component
class ApproveChangeProposalHandler implements CommandHandler<ApproveChangeProposal, ApproveChangeProposal.Result> {

    static final String PROPOSAL_EXPIRED = "PROPOSAL_EXPIRED";

    static final String PROPOSAL_NOT_PENDING = "PROPOSAL_NOT_PENDING";

    static final String UNKNOWN_TOOL = "UNKNOWN_TOOL";

    static final String CONCURRENT_APPEND = "CONCURRENT_APPEND";

    static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    static final String PROPOSAL_KEY_REVOKED = "PROPOSAL_KEY_REVOKED";

    static final String KEY_REVOKED = "KEY_REVOKED";

    private static final String VALIDATION_FAILED = "VALIDATION_FAILED";

    private static final Logger log = LoggerFactory.getLogger(ApproveChangeProposalHandler.class);

    private final ChangeProposalRepository proposals;
    private final List<ProposalExecutor<?>> executors;
    private final ObjectProvider<CommandBus> bus;
    private final ApiKeyService apiKeys;
    private final TransactionTemplate transactions;

    ApproveChangeProposalHandler(
            ChangeProposalRepository proposals,
            List<ProposalExecutor<?>> executors,
            ObjectProvider<CommandBus> bus,
            ApiKeyService apiKeys,
            PlatformTransactionManager transactionManager) {
        this.proposals = Objects.requireNonNull(proposals, "proposals");
        this.executors = List.copyOf(Objects.requireNonNull(executors, "executors"));
        this.bus = Objects.requireNonNull(bus, "command bus");
        this.apiKeys = Objects.requireNonNull(apiKeys, "api keys");
        TransactionTemplate template =
                new TransactionTemplate(Objects.requireNonNull(transactionManager, "transaction manager"));
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.transactions = template;
    }

    @Override
    public Class<ApproveChangeProposal> commandType() {
        return ApproveChangeProposal.class;
    }

    @Override
    public Optional<ProjectId> project(ApproveChangeProposal command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(ApproveChangeProposal command) {
        return Optional.empty();
    }

    @Override
    public Set<Action> requiredActions(ApproveChangeProposal command) {
        Objects.requireNonNull(command, "command");
        Optional<ChangeProposal> found = proposals.find(command.projectId(), command.proposalId());
        if (found.isEmpty()) {
            return Set.of(Action.VIEW_PROJECT);
        }
        return executor(found.get().tool())
                .map(exec -> union(
                        Action.VIEW_PROJECT, exec.requiredActions(found.get().arguments())))
                .orElseGet(() -> Set.of(Action.VIEW_PROJECT));
    }

    @Override
    public ApproveChangeProposal.Result handle(ApproveChangeProposal command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        ProjectId projectId = command.projectId();
        UUID proposalId = command.proposalId();
        ChangeProposal proposal =
                proposals.find(projectId, proposalId).orElseThrow(() -> new NotFoundException("proposal not found"));
        UserId approver = context.user();
        if (proposingKeyMissing(proposal)) {
            boolean rejected = Boolean.TRUE.equals(transactions.execute(
                    status -> proposals.rejectIfPending(projectId, proposalId, KEY_REVOKED, approver)));
            if (rejected) {
                log.info(
                        "rejected change proposal {} for project {} key revoked decided by {}",
                        proposalId,
                        projectId,
                        approver.value());
                throw new ConflictException(PROPOSAL_KEY_REVOKED, "the proposing API key has been revoked");
            }
            throw claimFailed(projectId, proposalId);
        }
        boolean claimed = Boolean.TRUE.equals(transactions.execute(status -> proposals.claim(projectId, proposalId)));
        if (!claimed) {
            throw claimFailed(projectId, proposalId);
        }
        Optional<ProposalExecutor<?>> foundExecutor = executor(proposal.tool());
        if (foundExecutor.isEmpty()) {
            writeBack(() -> proposals.markFailed(projectId, proposalId, UNKNOWN_TOOL, approver));
            throw new ConflictException(UNKNOWN_TOOL, "no executor for tool " + proposal.tool());
        }
        try {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                throw new IllegalStateException("approve must not run inside a transaction");
            }
            long revision = execute(foundExecutor.get(), proposal, approver);
            writeBack(() -> proposals.markApplied(projectId, proposalId, revision, approver));
            log.info(
                    "applied change proposal {} for project {} by {} revision {}",
                    proposalId,
                    projectId,
                    approver.value(),
                    revision);
            return new ApproveChangeProposal.Result(proposalId, ProposalStatus.APPLIED, revision);
        } catch (PermissionDeniedException | CreatePermissionDeniedException denied) {
            writeBack(() -> proposals.release(projectId, proposalId));
            throw denied;
        } catch (ConcurrentAppendException concurrent) {
            writeBack(() -> proposals.markFailed(projectId, proposalId, CONCURRENT_APPEND, approver));
            throw concurrent;
        } catch (ConflictException conflict) {
            writeBack(() -> proposals.markFailed(projectId, proposalId, conflict.code(), approver));
            throw conflict;
        } catch (NotFoundException missing) {
            writeBack(() -> proposals.markFailed(projectId, proposalId, missing.code(), approver));
            throw missing;
        } catch (IllegalArgumentException invalid) {
            writeBack(() -> proposals.markFailed(projectId, proposalId, VALIDATION_FAILED, approver));
            throw invalid;
        } catch (RuntimeException failure) {
            writeBack(() -> proposals.markFailed(projectId, proposalId, INTERNAL_ERROR, approver));
            throw failure;
        }
    }

    @SuppressWarnings("unchecked")
    private long execute(ProposalExecutor<?> executor, ChangeProposal proposal, UserId approver) {
        ProposalExecutor<Object> typed = (ProposalExecutor<Object>) executor;
        Command<Object> original = typed.toCommand(proposal.projectId(), proposal.arguments());
        Object result = bus.getObject()
                .execute(
                        approver,
                        new CommandOrigin.McpProposal(proposal.proposalId(), proposal.proposerId()),
                        original);
        return typed.revisionOf(result);
    }

    private boolean proposingKeyMissing(ChangeProposal proposal) {
        UUID keyId = proposal.apiKeyId();
        if (keyId == null) {
            return true;
        }
        return apiKeys.existingKeyNames(Set.of(keyId)).isEmpty();
    }

    private RuntimeException claimFailed(ProjectId projectId, UUID proposalId) {
        ChangeProposal current =
                proposals.find(projectId, proposalId).orElseThrow(() -> new NotFoundException("proposal not found"));
        if (current.status() == ProposalStatus.PENDING && proposals.expired(projectId, proposalId)) {
            return new ConflictException(PROPOSAL_EXPIRED, "proposal has expired");
        }
        return new ConflictException(PROPOSAL_NOT_PENDING, "proposal is not pending");
    }

    private void writeBack(BooleanSupplier action) {
        Boolean applied = transactions.execute(status -> action.getAsBoolean());
        if (!Boolean.TRUE.equals(applied)) {
            throw new IllegalStateException("proposal write-back did not apply");
        }
    }

    private Optional<ProposalExecutor<?>> executor(String tool) {
        return executors.stream().filter(item -> item.tool().equals(tool)).findFirst();
    }

    private static Set<Action> union(Action first, Set<Action> rest) {
        EnumSet<Action> actions = EnumSet.of(first);
        actions.addAll(rest);
        return Set.copyOf(actions);
    }
}
