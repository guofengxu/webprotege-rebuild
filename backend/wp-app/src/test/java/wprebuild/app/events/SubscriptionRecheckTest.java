package wprebuild.app.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import wprebuild.app.cluster.ClusterNotificationsResumed;
import wprebuild.kernel.id.ProjectId;

/**
 * Rechecks subscriptions for held projects after resume (P10-07, ADR-017 §5).
 *
 * <p>GateGuard facts: Surefire {@code SubscriptionRecheckTest} via
 * tasks/P10/P10-07-events-cluster-relay.md lines 34 and 53; Glob found no SubscriptionRecheckTest;
 * no production data files; user asked {@code 完成 P10-07}.
 */
class SubscriptionRecheckTest {

    @Test
    void resume_rechecks_each_held_project() {
        ProjectId first = ProjectId.random();
        ProjectId second = ProjectId.random();
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        SubscriptionRecheck recheck =
                new SubscriptionRecheck(() -> Set.of(first, second), revoker, hub, meters, Duration.ZERO);

        recheck.onNotificationsResumed(new ClusterNotificationsResumed());

        verify(revoker).revoke(first);
        verify(revoker).revoke(second);
        verify(hub, never()).disconnectAll(first);
        verify(hub, never()).disconnectAll(second);
        assertThat(meters.timer("wp.events.relay.recheck").count()).isEqualTo(1);
    }

    @Test
    void failed_recheck_disconnects_only_that_project() {
        ProjectId failing = ProjectId.random();
        ProjectId ok = ProjectId.random();
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        doThrow(new IllegalStateException("acl down")).when(revoker).revoke(failing);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        LinkedHashSet<ProjectId> held = new LinkedHashSet<>();
        held.add(failing);
        held.add(ok);
        SubscriptionRecheck recheck = new SubscriptionRecheck(() -> held, revoker, hub, meters, Duration.ZERO);

        recheck.onNotificationsResumed(new ClusterNotificationsResumed());

        verify(revoker).revoke(failing);
        verify(revoker).revoke(ok);
        verify(hub).disconnectAll(failing);
        verify(hub, never()).disconnectAll(ok);
        assertThat(meters.timer("wp.events.relay.recheck").count()).isEqualTo(1);
    }

    @Test
    void held_project_set_is_snapshotted_per_recheck() {
        ProjectId first = ProjectId.random();
        ProjectId second = ProjectId.random();
        AtomicReference<Set<ProjectId>> held = new AtomicReference<>(Set.of(first));
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        SubscriptionRecheck recheck =
                new SubscriptionRecheck(held::get, revoker, hub, new SimpleMeterRegistry(), Duration.ZERO);

        recheck.onNotificationsResumed(new ClusterNotificationsResumed());
        held.set(Set.of(second));
        recheck.onNotificationsResumed(new ClusterNotificationsResumed());

        verify(revoker).revoke(first);
        verify(revoker).revoke(second);
        verify(hub, never()).disconnectAll(first);
        verify(hub, never()).disconnectAll(second);
    }

    @Test
    void recheck_exception_is_swallowed_so_the_schedule_can_continue() {
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        SubscriptionRecheck recheck = new SubscriptionRecheck(
                () -> {
                    throw new IllegalStateException("loaded ids unavailable");
                },
                revoker,
                hub,
                new SimpleMeterRegistry(),
                Duration.ZERO);

        recheck.onNotificationsResumed(new ClusterNotificationsResumed());
        recheck.onNotificationsResumed(new ClusterNotificationsResumed());

        verify(revoker, never()).revoke(any());
        verify(hub, never()).disconnectAll(any());
    }
}
