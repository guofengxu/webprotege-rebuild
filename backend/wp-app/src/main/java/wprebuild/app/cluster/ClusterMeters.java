package wprebuild.app.cluster;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Micrometer names from ADR-017 §8. */
public final class ClusterMeters {

    private final MeterRegistry registry;
    private final AtomicInteger held = new AtomicInteger();
    private final AtomicInteger forwardActive = new AtomicInteger();
    private final Counter acquireOk;
    private final Counter acquireElsewhere;
    private final Timer renew;
    private final Counter renewFailures;
    private final Counter releaseFailures;
    private final Counter fenceRejected;
    private final Timer drain;
    private final Counter unreleased;
    private final Counter broadcastSendFailures;
    private final Counter broadcastReconnects;
    private final Counter broadcastHandlerErrors;
    private final Map<ProjectOwnershipLost.Reason, Counter> lost;

    public ClusterMeters(MeterRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        this.registry = registry;
        Gauge.builder("wp.cluster.leases.held", held, AtomicInteger::get).register(registry);
        Gauge.builder("wp.cluster.forward.active", forwardActive, AtomicInteger::get)
                .register(registry);
        this.acquireOk = Counter.builder("wp.cluster.lease.acquire")
                .tag("result", "acquired")
                .register(registry);
        this.acquireElsewhere = Counter.builder("wp.cluster.lease.acquire")
                .tag("result", "elsewhere")
                .register(registry);
        this.renew = Timer.builder("wp.cluster.lease.renew").register(registry);
        this.renewFailures = Counter.builder("wp.cluster.lease.renew.failures").register(registry);
        this.releaseFailures =
                Counter.builder("wp.cluster.lease.release.failures").register(registry);
        this.fenceRejected = Counter.builder("wp.cluster.fence.rejected").register(registry);
        this.drain = Timer.builder("wp.cluster.drain").register(registry);
        this.unreleased = Counter.builder("wp.cluster.drain.unreleased").register(registry);
        this.broadcastSendFailures =
                Counter.builder("wp.cluster.broadcast.send.failures").register(registry);
        this.broadcastReconnects =
                Counter.builder("wp.cluster.broadcast.reconnects").register(registry);
        this.broadcastHandlerErrors =
                Counter.builder("wp.cluster.broadcast.handler.errors").register(registry);
        this.lost = new EnumMap<>(ProjectOwnershipLost.Reason.class);
        for (ProjectOwnershipLost.Reason reason : ProjectOwnershipLost.Reason.values()) {
            lost.put(
                    reason,
                    Counter.builder("wp.cluster.lease.lost")
                            .tag("reason", reason.name())
                            .register(registry));
        }
    }

    void acquired() {
        acquireOk.increment();
    }

    void elsewhere() {
        acquireElsewhere.increment();
    }

    void renewNanos(long nanos) {
        renew.record(nanos, TimeUnit.NANOSECONDS);
    }

    void renewFailed() {
        renewFailures.increment();
    }

    void releaseFailed() {
        releaseFailures.increment();
    }

    void fenced() {
        fenceRejected.increment();
    }

    void lost(ProjectOwnershipLost.Reason reason) {
        lost.get(reason).increment();
    }

    void held(int count) {
        held.set(count);
    }

    void drainNanos(long nanos) {
        drain.record(nanos, TimeUnit.NANOSECONDS);
    }

    void unreleased(int count) {
        if (count > 0) {
            unreleased.increment(count);
        }
    }

    void forward(String outcome, long startedNanos) {
        Timer.builder("wp.cluster.forward")
                .tag("outcome", outcome)
                .register(registry)
                .record(Math.max(0, System.nanoTime() - startedNanos), TimeUnit.NANOSECONDS);
    }

    void mcpUnrouted(String reason) {
        Counter.builder("wp.cluster.mcp.unrouted")
                .tag("reason", Objects.requireNonNull(reason, "reason"))
                .register(registry)
                .increment();
    }

    void forwardBegin() {
        forwardActive.incrementAndGet();
    }

    void forwardEnd() {
        forwardActive.decrementAndGet();
    }

    void broadcastSent(String type) {
        Counter.builder("wp.cluster.broadcast.sent")
                .tag("type", Objects.requireNonNull(type, "type"))
                .register(registry)
                .increment();
    }

    void broadcastSendFailed() {
        broadcastSendFailures.increment();
    }

    void broadcastReceived(String type) {
        Counter.builder("wp.cluster.broadcast.received")
                .tag("type", Objects.requireNonNull(type, "type"))
                .register(registry)
                .increment();
    }

    void broadcastReconnect() {
        broadcastReconnects.increment();
    }

    void broadcastHandlerError() {
        broadcastHandlerErrors.increment();
    }

    double releaseFailureCount() {
        return releaseFailures.count();
    }
}
