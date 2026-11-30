package wprebuild.app.discussion;

import java.util.Objects;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Publishes discussion domain events after the surrounding transaction commits (P6-76).
 *
 * <p>GateGuard facts: called by discussion command handlers; Glob found none; no data files; user
 * asked 完成下一个任务卡.
 */
@Component
public class DiscussionEventPublisher {

    private final ApplicationEventPublisher events;

    public DiscussionEventPublisher(ApplicationEventPublisher events) {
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
