package wprebuild.app.events;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import wprebuild.app.cluster.ClusterNotificationsResumed;
import wprebuild.kernel.id.ProjectId;

/**
 * Rechecks event subscriptions for projects that still have subscribers on this instance (P10-07).
 *
 * <p>Missed notifies after a listen reconnect are covered immediately; a 5-minute sweep is the
 * fallback when a send is lost. Idle eviction can leave SSE sockets after the runtime is gone, so
 * the sweep uses {@link ProjectEventHub#subscribedProjectIds()} rather than held runtimes.
 *
 * <p>GateGuard facts: {@code SubscriptionRecheckTest}; Spring {@code ClusterNotificationsResumed}
 * listener; Glob found no SubscriptionRecheck.java; no production data files; user asked
 * {@code 请继续执行}.
 */
@Component
@ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
public final class SubscriptionRecheck implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionRecheck.class);
    private static final Duration DEFAULT_INTERVAL = Duration.ofMinutes(5);

    private final SubscriptionRevoker revoker;
    private final ProjectEventHub hub;
    private final Timer recheck;
    private final ScheduledExecutorService scheduler;
    private final boolean dispatchAsync;

    @Autowired
    public SubscriptionRecheck(SubscriptionRevoker revoker, ProjectEventHub hub, ObjectProvider<MeterRegistry> meters) {
        this(revoker, hub, meters.getIfAvailable(SimpleMeterRegistry::new), DEFAULT_INTERVAL);
    }

    SubscriptionRecheck(SubscriptionRevoker revoker, ProjectEventHub hub, MeterRegistry meters, Duration interval) {
        this.revoker = Objects.requireNonNull(revoker, "revoker");
        this.hub = Objects.requireNonNull(hub, "hub");
        Objects.requireNonNull(meters, "meters");
        Objects.requireNonNull(interval, "interval");
        this.recheck = Timer.builder("wp.events.relay.recheck").register(meters);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(
                Thread.ofVirtual().name("wp-events-recheck-", 0).factory());
        this.dispatchAsync = !interval.isZero() && !interval.isNegative();
        if (dispatchAsync) {
            long period = interval.toNanos();
            scheduler.scheduleAtFixedRate(this::recheckSubscriptions, period, period, TimeUnit.NANOSECONDS);
        }
    }

    @EventListener
    void onNotificationsResumed(ClusterNotificationsResumed event) {
        Objects.requireNonNull(event, "event");
        // Off the LISTEN thread in production; tests pass Duration.ZERO and run inline.
        if (dispatchAsync) {
            try {
                scheduler.execute(this::recheckSubscriptions);
            } catch (RejectedExecutionException ex) {
                log.warn("dropping subscription recheck after shutdown");
            }
        } else {
            recheckSubscriptions();
        }
    }

    void recheckSubscriptions() {
        try {
            recheck.record(this::recheckOnce);
        } catch (RuntimeException ex) {
            log.error("failed to recheck event subscriptions", ex);
        }
    }

    private void recheckOnce() {
        Set<ProjectId> projects = Set.copyOf(hub.subscribedProjectIds());
        for (ProjectId projectId : projects) {
            try {
                revoker.revoke(projectId);
            } catch (RuntimeException ex) {
                log.warn("failed to recheck event subscriptions for {}", projectId, ex);
                try {
                    hub.disconnectAll(projectId);
                } catch (RuntimeException nested) {
                    log.warn("failed to force-disconnect subscribers for {}", projectId, nested);
                }
            }
        }
    }

    @Override
    public void destroy() {
        List<Runnable> dropped = scheduler.shutdownNow();
        if (!dropped.isEmpty()) {
            log.warn("dropping {} queued subscription rechecks on shutdown", dropped.size());
        }
    }
}
