package wprebuild.app.cluster;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import wprebuild.kernel.id.ProjectId;

/** Cluster-mode ownership: HELD / RELEASING plus local validity (ADR-017). */
public final class ClusterProjectOwnership implements ProjectOwnership {

    private static final Logger log = LoggerFactory.getLogger(ClusterProjectOwnership.class);

    enum State {
        HELD,
        RELEASING
    }

    static final class Hold {
        final long epoch;
        volatile State state;
        volatile long deadlineNanos;

        Hold(long epoch, State state, long deadlineNanos) {
            this.epoch = epoch;
            this.state = state;
            this.deadlineNanos = deadlineNanos;
        }
    }

    private final JdbcProjectLeases leases;
    private final long localValidityNanos;
    private final LongSupplier nanoTime;
    private final ClusterMeters meters;
    private final DrainState drainState;
    private final ConcurrentHashMap<ProjectId, Hold> holds = new ConcurrentHashMap<>();

    public ClusterProjectOwnership(
            JdbcProjectLeases leases, Duration localValidity, LongSupplier nanoTime, ClusterMeters meters) {
        this(leases, localValidity, nanoTime, meters, new DrainState());
    }

    public ClusterProjectOwnership(
            JdbcProjectLeases leases,
            Duration localValidity,
            LongSupplier nanoTime,
            ClusterMeters meters,
            DrainState drainState) {
        this.leases = Objects.requireNonNull(leases, "leases");
        Objects.requireNonNull(localValidity, "localValidity");
        if (localValidity.isZero() || localValidity.isNegative()) {
            throw new IllegalArgumentException("local validity must be positive");
        }
        this.localValidityNanos = localValidity.toNanos();
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        this.meters = Objects.requireNonNull(meters, "meters");
        this.drainState = Objects.requireNonNull(drainState, "drainState");
    }

    @Override
    public Ownership acquire(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        OptionalLong held = heldEpoch(projectId);
        if (held.isPresent()) {
            return new Ownership.Owned(held.getAsLong());
        }
        if (drainState.draining()) {
            meters.elsewhere();
            return new Ownership.OwnedElsewhere("", "", Duration.ofSeconds(1));
        }
        JdbcProjectLeases.Issued<OptionalLong> result = leases.tryAcquire(projectId);
        if (result.value().isPresent()) {
            long epoch = result.value().getAsLong();
            remember(projectId, epoch, result.issuedAtNanos());
            meters.acquired();
            meters.held(heldCount());
            return new Ownership.Owned(epoch);
        }
        OptionalLong raced = heldEpoch(projectId);
        if (raced.isPresent()) {
            return new Ownership.Owned(raced.getAsLong());
        }
        meters.elsewhere();
        JdbcProjectLeases.Holder holder = leases.findHolder(projectId)
                .orElseGet(() -> new JdbcProjectLeases.Holder("unknown", null, Duration.ofSeconds(1)));
        String baseUrl = holder.baseUrl() == null ? "" : holder.baseUrl();
        return new Ownership.OwnedElsewhere(holder.instanceId(), baseUrl, holder.retryAfter());
    }

    @Override
    public OptionalLong heldEpoch(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        Hold hold = holds.get(projectId);
        if (hold == null || hold.state != State.HELD) {
            return OptionalLong.empty();
        }
        if (nanoTime.getAsLong() >= hold.deadlineNanos) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(hold.epoch);
    }

    @Override
    public void release(ProjectId projectId, long epoch) {
        Objects.requireNonNull(projectId, "project id");
        if (epoch < 1) {
            throw new IllegalArgumentException("epoch must be >= 1");
        }
        Hold hold = holds.get(projectId);
        if (hold == null || hold.epoch != epoch) {
            return;
        }
        hold.state = State.RELEASING;
        try {
            leases.release(projectId, epoch);
        } catch (RuntimeException failure) {
            log.warn("failed to release lease for project {} epoch {}", projectId, epoch, failure);
            meters.releaseFailed();
        } finally {
            holds.remove(projectId, hold);
            meters.held(heldCount());
        }
    }

    List<JdbcProjectLeases.HeldLease> snapshotHeld() {
        long now = nanoTime.getAsLong();
        List<JdbcProjectLeases.HeldLease> snapshot = new ArrayList<>();
        holds.forEach((projectId, hold) -> {
            if (hold.state == State.HELD && now < hold.deadlineNanos) {
                snapshot.add(new JdbcProjectLeases.HeldLease(projectId, hold.epoch));
            }
        });
        return List.copyOf(snapshot);
    }

    List<JdbcProjectLeases.HeldLease> snapshotForDrain() {
        List<JdbcProjectLeases.HeldLease> snapshot = new ArrayList<>();
        holds.forEach((projectId, hold) -> {
            if (hold.state == State.HELD) {
                snapshot.add(new JdbcProjectLeases.HeldLease(projectId, hold.epoch));
            }
        });
        return List.copyOf(snapshot);
    }

    List<JdbcProjectLeases.HeldLease> locallyExpired(long nowNanos) {
        List<JdbcProjectLeases.HeldLease> expired = new ArrayList<>();
        holds.forEach((projectId, hold) -> {
            if (hold.state == State.HELD && nowNanos >= hold.deadlineNanos) {
                expired.add(new JdbcProjectLeases.HeldLease(projectId, hold.epoch));
            }
        });
        return List.copyOf(expired);
    }

    void onRenewed(Set<ProjectId> renewed, long issuedAtNanos) {
        Objects.requireNonNull(renewed, "renewed");
        long deadline = issuedAtNanos + localValidityNanos;
        for (ProjectId projectId : renewed) {
            Hold hold = holds.get(projectId);
            if (hold != null && hold.state == State.HELD) {
                hold.deadlineNanos = deadline;
            }
        }
    }

    Optional<Hold> drop(ProjectId projectId, long epoch) {
        Objects.requireNonNull(projectId, "project id");
        if (epoch < 1) {
            throw new IllegalArgumentException("epoch must be >= 1");
        }
        Hold hold = holds.get(projectId);
        if (hold == null || hold.epoch != epoch) {
            return Optional.empty();
        }
        if (!holds.remove(projectId, hold)) {
            return Optional.empty();
        }
        meters.held(heldCount());
        return Optional.of(hold);
    }

    int heldCount() {
        int count = 0;
        long now = nanoTime.getAsLong();
        for (Hold hold : holds.values()) {
            if (hold.state == State.HELD && now < hold.deadlineNanos) {
                count++;
            }
        }
        return count;
    }

    void putHold(ProjectId projectId, long epoch, long issuedAtNanos) {
        remember(projectId, epoch, issuedAtNanos);
    }

    private void remember(ProjectId projectId, long epoch, long issuedAtNanos) {
        holds.put(projectId, new Hold(epoch, State.HELD, issuedAtNanos + localValidityNanos));
        meters.held(heldCount());
    }
}
