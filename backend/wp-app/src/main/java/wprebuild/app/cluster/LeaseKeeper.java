package wprebuild.app.cluster;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.SmartLifecycle;
import wprebuild.kernel.id.ProjectId;

/**
 * Registers the instance, renews held leases, and publishes {@link ProjectOwnershipLost}.
 *
 * <p>Tests inject the renewer and clock and call {@link #renewCycle()} without starting the thread.
 */
public final class LeaseKeeper implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(LeaseKeeper.class);

    @FunctionalInterface
    interface Renewer {
        JdbcProjectLeases.Issued<Set<ProjectId>> renew(List<JdbcProjectLeases.HeldLease> held);
    }

    @FunctionalInterface
    interface Heartbeat {
        void beat();
    }

    private final ClusterProjectOwnership ownership;
    private final Renewer renewer;
    private final Heartbeat heartbeat;
    private final Runnable onStart;
    private final LongSupplier nanoTime;
    private final Duration renewInterval;
    private final ApplicationEventPublisher events;
    private final Executor lostExecutor;
    private final ClusterMeters meters;
    private volatile boolean running;
    private volatile boolean renewFailures;
    private Thread thread;

    LeaseKeeper(
            ClusterProjectOwnership ownership,
            JdbcProjectLeases leases,
            ClusterProperties properties,
            ApplicationEventPublisher events,
            Executor lostExecutor,
            ClusterMeters meters) {
        this(
                ownership,
                leases::renew,
                leases::heartbeat,
                () -> {
                    leases.deleteStaleInstances(properties.leaseTtl().multipliedBy(10));
                    leases.register(properties.advertisedUrl());
                },
                System::nanoTime,
                properties.renewInterval(),
                events,
                lostExecutor,
                meters);
    }

    LeaseKeeper(
            ClusterProjectOwnership ownership,
            Renewer renewer,
            Heartbeat heartbeat,
            Runnable onStart,
            LongSupplier nanoTime,
            Duration renewInterval,
            ApplicationEventPublisher events,
            Executor lostExecutor,
            ClusterMeters meters) {
        this.ownership = Objects.requireNonNull(ownership, "ownership");
        this.renewer = Objects.requireNonNull(renewer, "renewer");
        this.heartbeat = Objects.requireNonNull(heartbeat, "heartbeat");
        this.onStart = Objects.requireNonNull(onStart, "onStart");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        this.renewInterval = Objects.requireNonNull(renewInterval, "renewInterval");
        this.events = Objects.requireNonNull(events, "events");
        this.lostExecutor = Objects.requireNonNull(lostExecutor, "lostExecutor");
        this.meters = Objects.requireNonNull(meters, "meters");
        if (renewInterval.isZero() || renewInterval.isNegative()) {
            throw new IllegalArgumentException("renew interval must be positive");
        }
    }

    void failRenewals(boolean fail) {
        this.renewFailures = fail;
    }

    void stopRenewals() {
        running = false;
        Thread current = thread;
        if (current != null) {
            current.interrupt();
        }
    }

    @Override
    public void start() {
        onStart.run();
        running = true;
        thread = Thread.ofVirtual().name("wp-cluster-lease").start(this::loop);
    }

    @Override
    public void stop() {
        stopRenewals();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void loop() {
        while (running) {
            try {
                Thread.sleep(renewInterval);
                renewCycle();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException failure) {
                log.warn("lease renew cycle failed", failure);
                meters.renewFailed();
            }
        }
    }

    void renewCycle() {
        publishExpired();
        List<JdbcProjectLeases.HeldLease> held = ownership.snapshotHeld();
        try {
            if (renewFailures) {
                throw new IllegalStateException("renewals disabled by test");
            }
            long started = nanoTime.getAsLong();
            JdbcProjectLeases.Issued<Set<ProjectId>> result = renewer.renew(held);
            meters.renewNanos(nanoTime.getAsLong() - started);
            ownership.onRenewed(result.value(), result.issuedAtNanos());
            Set<ProjectId> remaining = new HashSet<>(result.value());
            for (JdbcProjectLeases.HeldLease lease : held) {
                if (!remaining.contains(lease.projectId())) {
                    lose(lease, ProjectOwnershipLost.Reason.RENEW_MISSING);
                }
            }
        } catch (RuntimeException failure) {
            log.warn("lease renew failed", failure);
            meters.renewFailed();
        }
        try {
            heartbeat.beat();
        } catch (RuntimeException failure) {
            log.warn("cluster heartbeat failed", failure);
        }
        publishExpired();
    }

    private void publishExpired() {
        for (JdbcProjectLeases.HeldLease lease : ownership.locallyExpired(nanoTime.getAsLong())) {
            lose(lease, ProjectOwnershipLost.Reason.LOCAL_EXPIRED);
        }
    }

    private void lose(JdbcProjectLeases.HeldLease lease, ProjectOwnershipLost.Reason reason) {
        if (ownership.drop(lease.projectId(), lease.epoch()).isEmpty()) {
            return;
        }
        meters.lost(reason);
        lostExecutor.execute(() -> events.publishEvent(new ProjectOwnershipLost(lease.projectId(), reason)));
    }
}
