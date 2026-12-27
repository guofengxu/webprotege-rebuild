package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.PayloadApplicationEvent;
import wprebuild.app.cluster.ProjectOwnership.Ownership;
import wprebuild.kernel.id.ProjectId;

class LeaseKeeperTest {

    private final AtomicLong clock = new AtomicLong(0);
    private final List<ProjectOwnershipLost> lost = new CopyOnWriteArrayList<>();
    private final ClusterMeters meters = new ClusterMeters(new SimpleMeterRegistry());
    private final ApplicationEventPublisher events = this::collect;
    private JdbcProjectLeases leases;
    private ClusterProjectOwnership ownership;
    private LeaseKeeper keeper;

    @BeforeEach
    void setup() {
        leases = mock(JdbcProjectLeases.class);
        ownership = new ClusterProjectOwnership(leases, Duration.ofSeconds(5), clock::get, meters);
        keeper = keeper(held -> new JdbcProjectLeases.Issued<>(projectIds(held), clock.get()));
    }

    @Test
    void acquire_returns_owned_when_another_thread_already_remembered_the_hold() {
        ProjectId projectId = ProjectId.random();
        when(leases.tryAcquire(projectId)).thenAnswer(invocation -> {
            ownership.putHold(projectId, 1, clock.get());
            return new JdbcProjectLeases.Issued<>(OptionalLong.empty(), clock.get());
        });

        Ownership result = ownership.acquire(projectId);

        assertThat(result).isEqualTo(new Ownership.Owned(1));
        verify(leases, never()).findHolder(projectId);
    }

    @Test
    void acquire_does_not_rebind_after_local_expiry_even_if_the_database_row_is_still_ours() {
        ProjectId projectId = ProjectId.random();
        ownership.putHold(projectId, 1, 0);
        clock.set(Duration.ofSeconds(5).toNanos());
        when(leases.tryAcquire(projectId))
                .thenReturn(new JdbcProjectLeases.Issued<>(OptionalLong.empty(), clock.get()));
        when(leases.findHolder(projectId))
                .thenReturn(Optional.of(new JdbcProjectLeases.Holder("self", "http://a", Duration.ofSeconds(3))));

        Ownership result = ownership.acquire(projectId);

        assertThat(result).isEqualTo(new Ownership.OwnedElsewhere("self", "http://a", Duration.ofSeconds(3)));
        assertThat(ownership.heldEpoch(projectId)).isEmpty();
    }

    @Test
    void drop_leaves_a_newer_epoch_in_place() {
        ProjectId projectId = ProjectId.random();
        ownership.putHold(projectId, 1, 0);
        ownership.putHold(projectId, 2, 0);

        assertThat(ownership.drop(projectId, 1)).isEmpty();
        assertThat(ownership.heldEpoch(projectId)).hasValue(2);
    }

    @Test
    void continuous_renew_failure_expires_local_validity_and_publishes_for_each_held_project() {
        ProjectId one = ProjectId.random();
        ProjectId two = ProjectId.random();
        ownership.putHold(one, 1, 0);
        ownership.putHold(two, 1, 0);
        keeper = keeper(held -> {
            throw new IllegalStateException("renew down");
        });

        keeper.renewCycle();
        assertThat(lost).isEmpty();
        assertThat(ownership.heldEpoch(one)).hasValue(1);

        clock.set(Duration.ofSeconds(5).toNanos());
        keeper.renewCycle();

        assertThat(lost).extracting(ProjectOwnershipLost::projectId).containsExactlyInAnyOrder(one, two);
        assertThat(lost).allMatch(event -> event.reason() == ProjectOwnershipLost.Reason.LOCAL_EXPIRED);
        assertThat(ownership.heldEpoch(one)).isEmpty();
    }

    @Test
    void missing_renew_result_publishes_only_for_that_project() {
        ProjectId kept = ProjectId.random();
        ProjectId dropped = ProjectId.random();
        ownership.putHold(kept, 1, 0);
        ownership.putHold(dropped, 1, 0);
        keeper = keeper(held -> new JdbcProjectLeases.Issued<>(Set.of(kept), clock.get()));

        keeper.renewCycle();

        assertThat(lost).extracting(ProjectOwnershipLost::projectId).containsExactly(dropped);
        assertThat(lost.get(0).reason()).isEqualTo(ProjectOwnershipLost.Reason.RENEW_MISSING);
        assertThat(ownership.heldEpoch(kept)).hasValue(1);
        assertThat(ownership.heldEpoch(dropped)).isEmpty();
    }

    @Test
    void missing_renew_does_not_drop_a_newer_hold() {
        ProjectId projectId = ProjectId.random();
        ownership.putHold(projectId, 1, 0);
        keeper = keeper(held -> {
            ownership.putHold(projectId, 2, clock.get());
            return new JdbcProjectLeases.Issued<>(Set.of(), clock.get());
        });

        keeper.renewCycle();

        assertThat(ownership.heldEpoch(projectId)).hasValue(2);
        assertThat(lost).isEmpty();
    }

    @Test
    void release_failure_is_counted_and_the_project_is_not_renewed() {
        ProjectId projectId = ProjectId.random();
        ownership.putHold(projectId, 3, 0);
        doThrow(new IllegalStateException("release down")).when(leases).release(projectId, 3);
        List<List<JdbcProjectLeases.HeldLease>> renewals = new ArrayList<>();
        keeper = keeper(held -> {
            renewals.add(List.copyOf(held));
            return new JdbcProjectLeases.Issued<>(projectIds(held), clock.get());
        });

        ownership.release(projectId, 3);
        keeper.renewCycle();

        assertThat(meters.releaseFailureCount()).isEqualTo(1.0);
        assertThat(ownership.heldEpoch(projectId)).isEmpty();
        assertThat(renewals)
                .allMatch(batch ->
                        batch.stream().noneMatch(item -> item.projectId().equals(projectId)));
        verify(leases).release(projectId, 3);
    }

    private LeaseKeeper keeper(LeaseKeeper.Renewer renewer) {
        return new LeaseKeeper(
                ownership,
                renewer,
                () -> {},
                () -> {},
                clock::get,
                Duration.ofSeconds(1),
                events,
                Runnable::run,
                meters);
    }

    private void collect(Object event) {
        Object payload = event instanceof PayloadApplicationEvent<?> payloadEvent ? payloadEvent.getPayload() : event;
        if (payload instanceof ProjectOwnershipLost lostEvent) {
            lost.add(lostEvent);
        }
    }

    private static Set<ProjectId> projectIds(List<JdbcProjectLeases.HeldLease> held) {
        return held.stream().map(JdbcProjectLeases.HeldLease::projectId).collect(java.util.stream.Collectors.toSet());
    }
}
