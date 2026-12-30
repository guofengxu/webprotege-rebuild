package wprebuild.app.cluster;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Cluster component of readiness: drain, instance local validity, LISTEN connection (P10-10).
 *
 * <p>GateGuard facts: ClusterConfig bean {@code cluster}; health group in application.yaml;
 * ClusterHealthIndicatorTest; Glob found none; no data files; user asked
 * {@code 完成 P10-10-actuator-health-drain}.
 */
public final class ClusterHealthIndicator implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(ClusterHealthIndicator.class);

    private final ClusterProperties properties;
    private final DrainState drainState;
    private final Supplier<LeaseKeeper> leaseKeeper;
    private final Supplier<ClusterListener> listener;
    private final ApplicationEventPublisher events;
    private final AtomicReference<Status> lastStatus = new AtomicReference<>();
    private final AtomicBoolean refused = new AtomicBoolean();

    ClusterHealthIndicator(
            ClusterProperties properties,
            DrainState drainState,
            LeaseKeeper leaseKeeper,
            ClusterListener listener,
            ApplicationEventPublisher events) {
        this(properties, drainState, () -> leaseKeeper, () -> listener, events);
    }

    ClusterHealthIndicator(
            ClusterProperties properties,
            DrainState drainState,
            Supplier<LeaseKeeper> leaseKeeper,
            Supplier<ClusterListener> listener,
            ApplicationEventPublisher events) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.drainState = Objects.requireNonNull(drainState, "drain state");
        this.leaseKeeper = Objects.requireNonNull(leaseKeeper, "lease keeper");
        this.listener = Objects.requireNonNull(listener, "listener");
        this.events = Objects.requireNonNull(events, "events");
        this.drainState.onEnter(this::refuseTraffic);
    }

    @Override
    public Health health() {
        if (!properties.enabled()) {
            return up("single-instance");
        }
        if (drainState.draining()) {
            refuseTraffic();
            return outOfService("draining");
        }
        LeaseKeeper keeper = leaseKeeper.get();
        if (keeper == null || !keeper.isRunning()) {
            return outOfService("not-started");
        }
        if (keeper.localValidityExpired()) {
            return outOfService("local-validity-expired");
        }
        ClusterListener clusterListener = listener.get();
        if (clusterListener == null || !clusterListener.connected()) {
            return outOfService("listener-disconnected");
        }
        return up("ok");
    }

    private Health up(String reason) {
        logChange(Status.UP, reason);
        return Health.up().withDetail("reason", reason).build();
    }

    private Health outOfService(String reason) {
        logChange(Status.OUT_OF_SERVICE, reason);
        return Health.outOfService().withDetail("reason", reason).build();
    }

    private void logChange(Status status, String reason) {
        Status previous = lastStatus.getAndSet(status);
        if (previous == null) {
            if (status.equals(Status.UP)) {
                return;
            }
        } else if (previous.equals(status)) {
            return;
        }
        log.warn("cluster health changed to {} ({})", status.getCode(), reason);
    }

    private void refuseTraffic() {
        if (refused.compareAndSet(false, true)) {
            try {
                AvailabilityChangeEvent.publish(events, this, ReadinessState.REFUSING_TRAFFIC);
            } catch (RuntimeException failure) {
                refused.set(false);
                log.warn("failed to publish refusing-traffic", failure);
            }
        }
    }
}
