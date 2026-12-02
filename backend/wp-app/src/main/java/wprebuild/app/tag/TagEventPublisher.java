package wprebuild.app.tag;

import java.util.Objects;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Publishes tag domain events after the surrounding transaction commits (P6-94 / BS-24).
 *
 * <p>GateGuard facts: called by SetProjectTagsHandler and UpdateEntityTagsHandler; Glob found
 * DiscussionEventPublisher (discussion only); no data files; user asked {@code 完成下一个任务卡}.
 */
@Component
public class TagEventPublisher {

    private final ApplicationEventPublisher events;

    public TagEventPublisher(ApplicationEventPublisher events) {
        this.events = Objects.requireNonNull(events, "events");
    }

    public void publishAfterCommit(Object event) {
        Objects.requireNonNull(event, "event");
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            events.publishEvent(event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                events.publishEvent(event);
            }
        });
    }
}
