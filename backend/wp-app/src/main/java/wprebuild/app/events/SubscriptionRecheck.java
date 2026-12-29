package wprebuild.app.events;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import wprebuild.app.cluster.ClusterNotificationsResumed;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.kernel.id.ProjectId;

/**
 * Rechecks event subscriptions for projects this instance holds (P10-07, ADR-017 §5).
 *
 * <p>Missed notifies after a listen reconnect are covered immediately; a 5-minute sweep is the
 * fallback when a send is lost.
 *
 * <p>GateGuard facts: {@code EventsConfig} bean; {@code SubscriptionRecheckTest}; Spring
 * {@code ClusterNotificationsResumed} listener; Glob found no SubscriptionRecheck.java; no
 * production data files; user asked {@code 完成 P10-07}.
 */
@Component
@ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
public final class SubscriptionRecheck implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionRecheck.class);
    private static final Duration DEFAULT_INTERVAL = Duration.ofMinutes(5);

    private final Supplier<Set<ProjectId>> held;
    private final SubscriptionRevoker revoker;
    private final ProjectEventHub hub;
    private final Timer recheck;
    private final ScheduledExecutorService scheduler;
    private final boolean dispatchAsync;

    @Autowired
    public SubscriptionRecheck(
            ProjectRuntimeRegistry registry,
            SubscriptionRevoker revoker,
            ProjectEventHub hub,
            ObjectProvider<MeterRegistry> meters) {
        this(
                heldProjects(registry, hub),
                revoker,
                hub,
                meters.getIfAvailable(SimpleMeterRegistry::new),
                DEFAULT_INTERVAL);
    }

    SubscriptionRecheck(
            Supplier<Set<ProjectId>> held,
            SubscriptionRevoker revoker,
            ProjectEventHub hub,
            MeterRegistry meters,
            Duration interval) {
        this.held = Objects.requireNonNull(held, "held");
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
            scheduler.scheduleAtFixedRate(this::recheckHeld, period, period, TimeUnit.NANOSECONDS);
        }
    }

    @EventListener
    void onNotificationsResumed(ClusterNotificationsResumed event) {
        Objects.requireNonNull(event, "event");
        // Off the LISTEN thread in production; tests pass Duration.ZERO and run inline.
        if (dispatchAsync) {
            scheduler.execute(this::recheckHeld);
        } else {
            recheckHeld();
        }
    }

    void recheckHeld() {
        try {
            recheck.record(this::recheckHeldOnce);
        } catch (RuntimeException ex) {
            log.error("failed to recheck event subscriptions", ex);
        }
    }

    private void recheckHeldOnce() {
        Set<ProjectId> projects = Set.copyOf(held.get());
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
        scheduler.shutdownNow();
    }

    private static Supplier<Set<ProjectId>> heldProjects(ProjectRuntimeRegistry registry, ProjectEventHub hub) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(hub, "hub");
        return () -> {
            Set<ProjectId> ids = new LinkedHashSet<>(registry.loadedIds());
            ids.addAll(hub.subscribedProjectIds());
            return Set.copyOf(ids);
        };
    }
}
