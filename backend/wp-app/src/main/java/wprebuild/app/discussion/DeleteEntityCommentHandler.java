package wprebuild.app.discussion;

import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.app.shared.NotFoundException;
import wprebuild.app.shared.PermissionDeniedException;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link DeleteEntityComment}. Leaves empty threads in place (BS-19 / P6-76).
 *
 * <p>GateGuard facts: registered by CommandBus; deletes entity_discussion_comment rows; user asked
 * 完成下一个任务卡.
 */
@Component
class DeleteEntityCommentHandler implements CommandHandler<DeleteEntityComment, Void> {

    private final DiscussionThreadRepository threads;
    private final DiscussionEventPublisher events;

    DeleteEntityCommentHandler(DiscussionThreadRepository threads, DiscussionEventPublisher events) {
        this.threads = Objects.requireNonNull(threads, "threads");
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    public Class<DeleteEntityComment> commandType() {
        return DeleteEntityComment.class;
    }

    @Override
    public Optional<ProjectId> project(DeleteEntityComment command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(DeleteEntityComment command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.EDIT_OWN_OBJECT_COMMENT);
    }

    @Override
    @Transactional
    public Void handle(DeleteEntityComment command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        DiscussionThread thread = threads.findThread(command.threadId())
                .filter(t -> t.projectId().equals(command.projectId()))
                .orElseThrow(() -> new NotFoundException("discussion thread not found"));
        DiscussionComment existing = thread.comments().stream()
                .filter(c -> c.commentId().equals(command.commentId()))
                .findFirst()
                .orElseThrow(() -> new NotFoundException("discussion comment not found"));
        if (!existing.createdBy().equals(context.user())) {
            throw new PermissionDeniedException("permission denied");
        }
        if (!threads.deleteComment(thread.threadId(), command.commentId())) {
            throw new NotFoundException("discussion comment not found");
        }
        // BS-19 / P6-76: empty threads remain after the last comment is deleted.
        events.publishAfterCommit(new CommentDeletedEvent(
                command.projectId(), thread.threadId(), command.commentId(), thread.entityIri(), thread.entityType()));
        return null;
    }
}
