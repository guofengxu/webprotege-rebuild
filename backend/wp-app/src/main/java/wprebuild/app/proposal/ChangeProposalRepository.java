package wprebuild.app.proposal;

import java.time.Duration;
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
}
