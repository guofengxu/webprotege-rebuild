package wprebuild.app.discussion;

import java.time.Instant;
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
 * Handles {@link EditComment}. Author must match the caller (BS-19).
 *
 * <p>GateGuard facts: registered by CommandBus; updates entity_discussion_comment; user asked
 * 完成下一个任务卡.
 */
@Component
class EditCommentHandler implements CommandHandler<EditComment, DiscussionComment> {

    private final DiscussionThreadRepository threads;
    private final CommentRenderer renderer;
    private final DiscussionEventPublisher events;

    EditCommentHandler(DiscussionThreadRepository threads, CommentRenderer renderer, DiscussionEventPublisher events) {
        this.threads = Objects.requireNonNull(threads, "threads");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    public Class<EditComment> commandType() {
        return EditComment.class;
    }

    @Override
    public Optional<ProjectId> project(EditComment command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(EditComment command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.EDIT_OWN_OBJECT_COMMENT);
    }

    @Override
    @Transactional
    public DiscussionComment handle(EditComment command, CommandContext context) {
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
        DiscussionComment updated = new DiscussionComment(
                existing.commentId(),
                existing.threadId(),
                existing.createdBy(),
                existing.createdAt(),
                Optional.of(Instant.now()),
                command.body(),
                renderer.render(command.body()),
                existing.position());
        threads.updateComment(updated);
        events.publishAfterCommit(new CommentUpdatedEvent(command.projectId(), thread.threadId(), updated));
        return updated;
    }
}
