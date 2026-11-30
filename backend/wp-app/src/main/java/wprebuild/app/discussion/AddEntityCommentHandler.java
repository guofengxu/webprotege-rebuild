package wprebuild.app.discussion;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.app.shared.NotFoundException;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link AddEntityComment}. CLOSED threads accept replies without reopening (BS-19).
 *
 * <p>GateGuard facts: registered by CommandBus; writes entity_discussion_comment; user asked
 * 完成下一个任务卡.
 */
@Component
class AddEntityCommentHandler implements CommandHandler<AddEntityComment, DiscussionComment> {

    private final DiscussionThreadRepository threads;
    private final CommentRenderer renderer;
    private final DiscussionEventPublisher events;

    AddEntityCommentHandler(
            DiscussionThreadRepository threads, CommentRenderer renderer, DiscussionEventPublisher events) {
        this.threads = Objects.requireNonNull(threads, "threads");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    public Class<AddEntityComment> commandType() {
        return AddEntityComment.class;
    }

    @Override
    public Optional<ProjectId> project(AddEntityComment command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(AddEntityComment command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.CREATE_OBJECT_COMMENT);
    }

    @Override
    @Transactional
    public DiscussionComment handle(AddEntityComment command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        DiscussionThread thread = threads.findThread(command.threadId())
                .filter(t -> t.projectId().equals(command.projectId()))
                .orElseThrow(() -> new NotFoundException("discussion thread not found"));
        int nextPosition = thread.comments().stream()
                        .mapToInt(DiscussionComment::position)
                        .max()
                        .orElse(-1)
                + 1;
        DiscussionComment comment = new DiscussionComment(
                UUID.randomUUID(),
                thread.threadId(),
                context.user(),
                Instant.now(),
                Optional.empty(),
                command.body(),
                renderer.render(command.body()),
                nextPosition);
        threads.addComment(comment);
        int entityComments = countEntityComments(command.projectId(), thread.entityIri(), thread.entityType());
        int openComments = countOpenComments(command.projectId(), thread.entityIri(), thread.entityType());
        events.publishAfterCommit(new CommentPostedEvent(
                command.projectId(),
                thread.threadId(),
                thread.entityIri(),
                thread.entityType(),
                comment,
                entityComments,
                openComments));
        return comment;
    }

    private int countEntityComments(ProjectId projectId, String entityIri, String entityType) {
        return threads.findThreadsByEntity(projectId, entityIri, entityType).stream()
                .mapToInt(t -> t.comments().size())
                .sum();
    }

    private int countOpenComments(ProjectId projectId, String entityIri, String entityType) {
        return threads.findThreadsByEntity(projectId, entityIri, entityType).stream()
                .filter(t -> t.status() == DiscussionStatus.OPEN)
                .mapToInt(t -> t.comments().size())
                .sum();
    }
}
