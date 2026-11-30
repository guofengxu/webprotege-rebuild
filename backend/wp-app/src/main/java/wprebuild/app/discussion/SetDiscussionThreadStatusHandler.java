package wprebuild.app.discussion;

import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.app.shared.NotFoundException;
import wprebuild.kernel.id.ProjectId;

/**
 * Handles {@link SetDiscussionThreadStatus}.
 *
 * <p>GateGuard facts: registered by CommandBus; updates entity_discussion_thread.status; user asked
 * 完成下一个任务卡.
 */
@Component
class SetDiscussionThreadStatusHandler implements CommandHandler<SetDiscussionThreadStatus, DiscussionThread> {

    private final DiscussionThreadRepository threads;
    private final DiscussionEventPublisher events;

    SetDiscussionThreadStatusHandler(DiscussionThreadRepository threads, DiscussionEventPublisher events) {
        this.threads = Objects.requireNonNull(threads, "threads");
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    public Class<SetDiscussionThreadStatus> commandType() {
        return SetDiscussionThreadStatus.class;
    }

    @Override
    public Optional<ProjectId> project(SetDiscussionThreadStatus command) {
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(SetDiscussionThreadStatus command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.SET_OBJECT_COMMENT_STATUS);
    }

    @Override
    @Transactional
    public DiscussionThread handle(SetDiscussionThreadStatus command, CommandContext context) {
        Objects.requireNonNull(context, "context");
        DiscussionThread existing = threads.findThread(command.threadId())
                .filter(t -> t.projectId().equals(command.projectId()))
                .orElseThrow(() -> new NotFoundException("discussion thread not found"));
        DiscussionThread updated = threads.setStatus(command.threadId(), command.status())
                .orElseThrow(() -> new NotFoundException("discussion thread not found"));
        int openComments = countOpenComments(command.projectId(), existing.entityIri(), existing.entityType());
        events.publishAfterCommit(new DiscussionThreadStatusChangedEvent(
                command.projectId(),
                updated.threadId(),
                updated.entityIri(),
                updated.entityType(),
                updated.status(),
                openComments));
        return updated;
    }

    private int countOpenComments(ProjectId projectId, String entityIri, String entityType) {
        return threads.findThreadsByEntity(projectId, entityIri, entityType).stream()
                .filter(t -> t.status() == DiscussionStatus.OPEN)
                .mapToInt(t -> t.comments().size())
                .sum();
    }
}
