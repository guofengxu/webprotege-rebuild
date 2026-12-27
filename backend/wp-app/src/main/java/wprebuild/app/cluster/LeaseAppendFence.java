package wprebuild.app.cluster;

import java.util.Objects;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import wprebuild.app.revision.AppendFence;
import wprebuild.app.revision.ProjectFencedException;
import wprebuild.kernel.id.ProjectId;

/** Write fence: {@code select … for share} in the append transaction (ADR-017). */
public final class LeaseAppendFence implements AppendFence {

    private static final String FENCE_SQL = """
            select 1 from project_leases
             where project_id = ? and instance_id = ? and epoch = ? and expires_at > clock_timestamp()
               for share
            """;

    private final JdbcClient jdbc;
    private final ClusterProjectOwnership ownership;
    private final String instanceId;
    private final ApplicationEventPublisher events;
    private final Executor lostExecutor;
    private final ClusterMeters meters;
    private volatile CountDownLatch pauseBeforeCheck;
    private volatile CountDownLatch arrivedAtCheck;

    public LeaseAppendFence(
            JdbcClient jdbc,
            ClusterProjectOwnership ownership,
            String instanceId,
            ApplicationEventPublisher events,
            Executor lostExecutor,
            ClusterMeters meters) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.ownership = Objects.requireNonNull(ownership, "ownership");
        this.instanceId = Objects.requireNonNull(instanceId, "instance id");
        this.events = Objects.requireNonNull(events, "events");
        this.lostExecutor = Objects.requireNonNull(lostExecutor, "lostExecutor");
        this.meters = Objects.requireNonNull(meters, "meters");
    }

    void pauseBeforeCheck(CountDownLatch latch) {
        pauseBeforeCheck(latch, null);
    }

    void pauseBeforeCheck(CountDownLatch pause, CountDownLatch arrived) {
        this.pauseBeforeCheck = pause;
        this.arrivedAtCheck = arrived;
    }

    @Override
    public void check(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        awaitPause();
        OptionalLong epoch = ownership.heldEpoch(projectId);
        if (epoch.isEmpty()) {
            meters.fenced();
            throw new ProjectFencedException(projectId);
        }
        boolean held = jdbc.sql(FENCE_SQL)
                .param(projectId.value())
                .param(instanceId)
                .param(epoch.getAsLong())
                .query(Integer.class)
                .optional()
                .isPresent();
        if (!held) {
            meters.fenced();
            meters.lost(ProjectOwnershipLost.Reason.FENCED);
            ownership.drop(projectId, epoch.getAsLong());
            lostExecutor.execute(
                    () -> events.publishEvent(new ProjectOwnershipLost(projectId, ProjectOwnershipLost.Reason.FENCED)));
            throw new ProjectFencedException(projectId);
        }
    }

    private void awaitPause() {
        CountDownLatch arrived = arrivedAtCheck;
        if (arrived != null) {
            arrived.countDown();
        }
        CountDownLatch latch = pauseBeforeCheck;
        if (latch == null) {
            return;
        }
        try {
            latch.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while pausing the append fence", interrupted);
        }
    }
}
