package wprebuild.app.discussion;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import wprebuild.kernel.id.ProjectId;

/** Persistence for entity discussion threads and comments (BS-19 / P6-74). */
public interface DiscussionThreadRepository {

    List<DiscussionThread> findThreadsByEntity(ProjectId projectId, String entityIri, String entityType);

    Optional<DiscussionThread> findThread(UUID threadId);

    Optional<DiscussionComment> findComment(UUID commentId);

    Optional<DiscussionThread> findThreadByCommentId(UUID commentId);

    /** Inserts the thread and its comments (positions must be unique within the thread). */
    void saveThread(DiscussionThread thread);

    /**
     * Deletes every thread for the project (comments cascade). Used by migration import replace /
     * clear-then-write.
     */
    void deleteByProject(ProjectId projectId);

    void addComment(DiscussionComment comment);

    void updateComment(DiscussionComment comment);

    /** Returns {@code false} when no matching comment existed for the thread. */
    boolean deleteComment(UUID threadId, UUID commentId);

    Optional<DiscussionThread> setStatus(UUID threadId, DiscussionStatus status);

    /** Deletes the thread; comments cascade via FK. Returns {@code false} when absent. */
    boolean deleteThread(UUID threadId);

    /**
     * Retargets all threads for {@code fromIri}/{@code fromType} to {@code toIri}/{@code toType}.
     * Returns the number of threads updated.
     */
    int replaceEntity(ProjectId projectId, String fromIri, String fromType, String toIri, String toType);

    /** Entities in the project that have at least one comment, with thread/comment aggregates. */
    List<CommentedEntitySummary> listCommentedEntities(ProjectId projectId);
}
