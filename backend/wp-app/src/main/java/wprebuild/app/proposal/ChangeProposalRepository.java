package wprebuild.app.proposal;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/** Persistence for {@code change_proposal}. Timestamps always come from the database {@code now()}. */
public interface ChangeProposalRepository {

    ChangeProposal insert(
            UUID proposalId,
            ProjectId projectId,
            UserId proposerId,
            UUID apiKeyId,
            String tool,
            JsonNode arguments,
            String summary,
            String description,
            long baseRevision,
            Duration ttl);

    Optional<ChangeProposal> find(ProjectId projectId, UUID proposalId);

    /** Newest first. {@code state} null means every read-out state. */
    List<ChangeProposal> list(ProjectId projectId, ProposalState state, int page, int size);

    long count(ProjectId projectId, ProposalState state);

    /**
     * Sets a pending, unexpired proposal to {@code REJECTED}. {@code where status='PENDING' and
     * expires_at > now()}.
     */
    boolean reject(ProjectId projectId, UUID proposalId, UserId decidedBy);

    /**
     * Sets the proposer's pending proposal to {@code REJECTED} with {@code failure_code = WITHDRAWN}.
     */
    boolean withdraw(ProjectId projectId, UUID proposalId, UserId proposer);

    /**
     * Marks a timed-out {@code EXECUTING} proposal as {@code APPLIED}. {@code where status='EXECUTING'
     * and claimed_at <= now() - executing-timeout}.
     */
    boolean resolveApplied(ProjectId projectId, UUID proposalId, long rev, UserId decidedBy);

    /**
     * Marks a timed-out {@code EXECUTING} proposal as {@code FAILED} with {@code failure_code =
     * ABANDONED}.
     */
    boolean resolveAbandoned(ProjectId projectId, UUID proposalId, UserId decidedBy);

    /**
     * Claims a pending, unexpired proposal. {@code update ... set status='EXECUTING', claimed_at=now()
     * where status='PENDING' and expires_at > now()}.
     */
    boolean claim(ProjectId projectId, UUID proposalId);

    /** True when {@code expires_at <= now()}. */
    boolean expired(ProjectId projectId, UUID proposalId);

    boolean release(ProjectId projectId, UUID proposalId);

    boolean markApplied(ProjectId projectId, UUID proposalId, long rev, UserId decidedBy);

    boolean markFailed(ProjectId projectId, UUID proposalId, String code, UserId decidedBy);

    /**
     * Sets a pending proposal to {@code REJECTED} with {@code failure_code}. Returns false when the
     * row is no longer pending.
     */
    boolean rejectIfPending(ProjectId projectId, UUID proposalId, String failureCode, UserId decidedBy);

    /** Proposals created by {@code proposerId} with {@code created_at > now() - window}. */
    long countCreatedSince(UserId proposerId, Duration window);

    /** Unexpired {@code PENDING} proposals by this proposer in this project. */
    long countPendingUnexpired(UserId proposerId, ProjectId projectId);

    /**
     * Newest first. Only rows whose {@code proposer_id} and {@code api_key_id} match. {@code state}
     * null means every read-out state.
     */
    List<ChangeProposal> listOwnKey(
            ProjectId projectId, UserId proposerId, UUID apiKeyId, ProposalState state, int limit);

    Optional<ChangeProposal> findOwnKey(ProjectId projectId, UUID proposalId, UserId proposerId, UUID apiKeyId);
}
