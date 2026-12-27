package wprebuild.app.events;

import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import wprebuild.app.cluster.ProjectOwnershipLost;

/**
 * Closes SSE and long-polls and drops the ring when this instance loses a project (P10-02).
 *
 * <p>GateGuard facts: Spring {@code @EventListener} for {@code ProjectOwnershipLost};
 * OwnershipLostListenerTest; Glob found none; no data files; user asked {@code 完成 P10-02}.
 */
@Component
public final class OwnershipLostListener {

    private static final Logger log = LoggerFactory.getLogger(OwnershipLostListener.class);

    private final ProjectEventHub hub;

    public OwnershipLostListener(ProjectEventHub hub) {
        this.hub = Objects.requireNonNull(hub, "hub");
    }

    @Order(Ordered.LOWEST_PRECEDENCE)
    @EventListener
    void onOwnershipLost(ProjectOwnershipLost event) {
        Objects.requireNonNull(event, "event");
        try {
            hub.disconnectAll(event.projectId());
            hub.forget(event.projectId());
        } catch (RuntimeException failure) {
            log.warn("failed to drop event subscribers for {}", event.projectId(), failure);
        }
    }
}
