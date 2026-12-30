package wprebuild.app.cluster;

import java.time.Duration;
import java.util.ArrayList;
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
    private final Duration drainDelay;
    private final Duration shutdownTimeout;
    private final ApplicationEventPublisher events;
    private final Executor lostExecutor;
    private final ClusterMeters meters;
    private final DrainState drainState;
    private final Runnable markDraining;
    private final Runnable deleteInstance;
    private final long localValidityNanos;
    private volatile long validUntilNanos;
    private volatile boolean running;
    private volatile boolean renewFailures;
    private Thread thread;

    LeaseKeeper(
            ClusterProjectOwnership ownership,
            JdbcProjectLeases leases,
            ClusterProperties properties,
            ApplicationEventPublisher events,
            Executor lostExecutor,
            ClusterMeters meters,
            DrainState drainState,
            Duration shutdownTimeout) {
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
                properties.drainDelay(),
                shutdownTimeout,
                events,
                lostExecutor,
                meters,
                drainState,
                leases::markDraining,
                leases::deleteInstance,
                properties.localValidity());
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
        this(
                ownership,
                renewer,
                heartbeat,
                onStart,
                nanoTime,
                renewInterval,
                Duration.ZERO,
                Duration.ofSeconds(30),
                events,
                lostExecutor,
                meters,
                new DrainState(),
                () -> {},
                () -> {},
                Duration.ofHours(1));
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
            ClusterMeters meters,
            Duration localValidity) {
        this(
                ownership,
                renewer,
                heartbeat,
                onStart,
                nanoTime,
                renewInterval,
                Duration.ZERO,
                Duration.ofSeconds(30),
                events,
                lostExecutor,
                meters,
                new DrainState(),
                () -> {},
                () -> {},
                localValidity);
    }

    LeaseKeeper(
            ClusterProjectOwnership ownership,
            Renewer renewer,
            Heartbeat heartbeat,
            Runnable onStart,
            LongSupplier nanoTime,
            Duration renewInterval,
            Duration drainDelay,
            Duration shutdownTimeout,
            ApplicationEventPublisher events,
            Executor lostExecutor,
            ClusterMeters meters,
            DrainState drainState,
            Runnable markDraining,
            Runnable deleteInstance,
            Duration localValidity) {
        this.ownership = Objects.requireNonNull(ownership, "ownership");
        this.renewer = Objects.requireNonNull(renewer, "renewer");
        this.heartbeat = Objects.requireNonNull(heartbeat, "heartbeat");
        this.onStart = Objects.requireNonNull(onStart, "onStart");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        this.renewInterval = Objects.requireNonNull(renewInterval, "renewInterval");
        this.drainDelay = Objects.requireNonNull(drainDelay, "drainDelay");
        this.shutdownTimeout = Objects.requireNonNull(shutdownTimeout, "shutdownTimeout");
        this.events = Objects.requireNonNull(events, "events");
        this.lostExecutor = Objects.requireNonNull(lostExecutor, "lostExecutor");
        this.meters = Objects.requireNonNull(meters, "meters");
        this.drainState = Objects.requireNonNull(drainState, "drainState");
        this.markDraining = Objects.requireNonNull(markDraining, "markDraining");
        this.deleteInstance = Objects.requireNonNull(deleteInstance, "deleteInstance");
        Objects.requireNonNull(localValidity, "localValidity");
        if (renewInterval.isZero() || renewInterval.isNegative()) {
            throw new IllegalArgumentException("renew interval must be positive");
        }
        if (drainDelay.isNegative()) {
            throw new IllegalArgumentException("drain delay must not be negative");
        }
        if (shutdownTimeout.isZero() || shutdownTimeout.isNegative()) {
            throw new IllegalArgumentException("shutdown timeout must be positive");
        }
        if (localValidity.isZero() || localValidity.isNegative()) {
            throw new IllegalArgumentException("local validity must be positive");
        }
        this.localValidityNanos = localValidity.toNanos();
        this.validUntilNanos = this.nanoTime.getAsLong() + this.localValidityNanos;
    }

    boolean localValidityExpired() {
        return nanoTime.getAsLong() >= validUntilNanos;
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
        validUntilNanos = nanoTime.getAsLong() + localValidityNanos;
        running = true;
        thread = Thread.ofVirtual().name("wp-cluster-lease").start(this::loop);
    }

    @Override
    public void stop() {
        if (!running && drainState.draining()) {
            return;
        }
        drain();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        // Higher than WebServerGracefulShutdownLifecycle (MAX_VALUE - 1024) so drain-delay
        // still serves HTTP and acquire can return 503 (ADR-017 §8).
        return Integer.MAX_VALUE;
    }

    private void drain() {
        long started = nanoTime.getAsLong();
        try {
            drainState.enter();
        } catch (RuntimeException failure) {
            log.warn("failed to enter drain state", failure);
        }
        try {
            markDraining.run();
        } catch (RuntimeException failure) {
            log.warn("failed to mark cluster instance as draining", failure);
        }
        sleepDrainDelay();
        ArrayList<ProjectId> leftover = new ArrayList<>();
        long deadline = started + shutdownTimeout.toNanos();
        for (JdbcProjectLeases.HeldLease lease : ownership.snapshotForDrain()) {
            if (nanoTime.getAsLong() >= deadline) {
                leftover.add(lease.projectId());
                continue;
            }
            try {
                meters.lost(ProjectOwnershipLost.Reason.DRAIN);
                events.publishEvent(new ProjectOwnershipLost(lease.projectId(), ProjectOwnershipLost.Reason.DRAIN));
            } catch (RuntimeException failure) {
                log.warn("failed to publish drain ownership lost for {}", lease.projectId(), failure);
            }
            try {
                ownership.release(lease.projectId(), lease.epoch());
            } catch (RuntimeException failure) {
                log.warn("failed to release lease for {} during drain", lease.projectId(), failure);
            }
        }
        if (!leftover.isEmpty()) {
            log.error("drain timed out with {} unreleased lease(s): {}", leftover.size(), leftover);
            meters.unreleased(leftover.size());
        }
        try {
            deleteInstance.run();
        } catch (RuntimeException failure) {
            log.error("failed to delete cluster instance row", failure);
        }
        stopRenewals();
        meters.drainNanos(nanoTime.getAsLong() - started);
    }

    private void sleepDrainDelay() {
        if (drainDelay.isZero()) {
            return;
        }
        try {
            Thread.sleep(drainDelay.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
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
        if (drainState.draining()) {
            return;
        }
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
            validUntilNanos = nanoTime.getAsLong() + localValidityNanos;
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
