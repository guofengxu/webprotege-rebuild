package wprebuild.app.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import wprebuild.app.cluster.ClusterNotificationsResumed;
import wprebuild.kernel.id.ProjectId;

/**
 * Rechecks subscriptions for projects that still have subscribers after resume (P10-07).
 *
 * <p>GateGuard facts: Surefire {@code SubscriptionRecheckTest} via
 * tasks/P10/P10-07-events-cluster-relay.md lines 42 and 62; Glob found no SubscriptionRecheckTest;
 * no production data files; user asked {@code 请继续执行}.
 */
class SubscriptionRecheckTest {

    @Test
    void resume_rechecks_subscribed_projects_including_those_no_longer_held() {
        ProjectId notHeld = ProjectId.random();
        ProjectId held = ProjectId.random();
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        when(hub.subscribedProjectIds()).thenReturn(Set.of(notHeld, held));
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        SubscriptionRecheck recheck = new SubscriptionRecheck(revoker, hub, meters, Duration.ZERO);

        recheck.onNotificationsResumed(new ClusterNotificationsResumed());

        verify(revoker).revoke(notHeld);
        verify(revoker).revoke(held);
        verify(hub, never()).disconnectAll(notHeld);
        verify(hub, never()).disconnectAll(held);
        assertThat(meters.timer("wp.events.relay.recheck").count()).isEqualTo(1);
    }

    @Test
    void failed_recheck_disconnects_only_that_project() {
        ProjectId failing = ProjectId.random();
        ProjectId ok = ProjectId.random();
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        doThrow(new IllegalStateException("acl down")).when(revoker).revoke(failing);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        LinkedHashSet<ProjectId> subscribed = new LinkedHashSet<>();
        subscribed.add(failing);
        subscribed.add(ok);
        when(hub.subscribedProjectIds()).thenReturn(subscribed);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        SubscriptionRecheck recheck = new SubscriptionRecheck(revoker, hub, meters, Duration.ZERO);

        recheck.onNotificationsResumed(new ClusterNotificationsResumed());

        verify(revoker).revoke(failing);
        verify(revoker).revoke(ok);
        verify(hub).disconnectAll(failing);
        verify(hub, never()).disconnectAll(ok);
        assertThat(meters.timer("wp.events.relay.recheck").count()).isEqualTo(1);
    }

    @Test
    void subscribed_set_is_snapshotted_per_recheck() {
        ProjectId first = ProjectId.random();
        ProjectId second = ProjectId.random();
        SubscriptionRevoker revoker = mock(SubscriptionRevoker.class);
        ProjectEventHub hub = mock(ProjectEventHub.class);
        when(hub.subscribedProjectIds()).thenReturn(Set.of(first), Set.of(second));
        SubscriptionRecheck recheck = new SubscriptionRecheck(revoker, hub, new SimpleMeterRegistry(), Duration.ZERO);

        recheck.onNotificationsResumed(new ClusterNotificationsResumed());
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
        when(hub.subscribedProjectIds()).thenThrow(new IllegalStateException("subscribed ids unavailable"));
        SubscriptionRecheck recheck = new SubscriptionRecheck(revoker, hub, new SimpleMeterRegistry(), Duration.ZERO);

        recheck.onNotificationsResumed(new ClusterNotificationsResumed());
        recheck.onNotificationsResumed(new ClusterNotificationsResumed());

        verify(revoker, never()).revoke(any());
        verify(hub, never()).disconnectAll(any());
    }
}
