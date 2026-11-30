package wprebuild.app.discussion;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link CreateEntityDiscussionThread}.
 *
 * <p>GateGuard facts: registered by CommandBus; writes entity_discussion_thread/comment; user asked
 * 完成下一个任务卡.
 */
@Component
class CreateEntityDiscussionThreadHandler
        implements CommandHandler<CreateEntityDiscussionThread, List<DiscussionThread>> {

    private final DiscussionThreadRepository threads;
    private final CommentRenderer renderer;
    private final DiscussionEventPublisher events;

    CreateEntityDiscussionThreadHandler(
            DiscussionThreadRepository threads, CommentRenderer renderer, DiscussionEventPublisher events) {
        this.threads = Objects.requireNonNull(threads, "threads");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    public Class<CreateEntityDiscussionThread> commandType() {
        return CreateEntityDiscussionThread.class;
    }

    @Override
    public Optional<ProjectId> project(CreateEntityDiscussionThread command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(CreateEntityDiscussionThread command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.CREATE_OBJECT_COMMENT);
    }

    @Override
    @Transactional
    public List<DiscussionThread> handle(CreateEntityDiscussionThread command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        UUID threadId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        Instant now = Instant.now();
        DiscussionComment first = new DiscussionComment(
                commentId,
                threadId,
                context.user(),
                now,
                Optional.empty(),
                command.body(),
                renderer.render(command.body()),
                0);
        DiscussionThread thread = new DiscussionThread(
                threadId,
                command.projectId(),
                command.entityIri(),
                command.entityType(),
                DiscussionStatus.OPEN,
                List.of(first));
        threads.saveThread(thread);
        int entityComments = countEntityComments(command.projectId(), command.entityIri(), command.entityType());
        int openComments = countOpenComments(command.projectId(), command.entityIri(), command.entityType());
        events.publishAfterCommit(new DiscussionThreadCreatedEvent(
                command.projectId(), threadId, command.entityIri(), command.entityType(), first));
        events.publishAfterCommit(new CommentPostedEvent(
                command.projectId(),
                threadId,
                command.entityIri(),
                command.entityType(),
                first,
                entityComments,
                openComments));
        return threads.findThreadsByEntity(command.projectId(), command.entityIri(), command.entityType());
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
