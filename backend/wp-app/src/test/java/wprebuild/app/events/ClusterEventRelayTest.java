package wprebuild.app.events;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.RoleAssignmentsChanged;
import wprebuild.app.access.UserDeleted;
import wprebuild.app.cluster.ClusterBroadcast;
import wprebuild.app.cluster.ClusterMessageReceived;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Encodes, retries, and republishes cluster event relays (P10-07, ADR-017 §5).
 *
 * <p>GateGuard facts: Surefire {@code ClusterEventRelayTest} via tasks/P10/P10-07-events-cluster-relay.md
 * lines 40 and 62; Glob found no ClusterEventRelayTest; no production data files; user asked
 * {@code 请继续执行}.
 */
class ClusterEventRelayTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void local_role_assignments_and_user_deleted_are_encoded_and_sent() {
        FakeBroadcast broadcast = new FakeBroadcast();
        ClusterEventRelay relay = relay(broadcast, event -> {});

        ProjectId projectId = ProjectId.random();
        UserId userId = new UserId("deleted-user");
        relay.onRoleAssignments(new RoleAssignmentsChanged(projectId));
        relay.onUserDeleted(new UserDeleted(userId));

        assertThat(broadcast.sent).hasSize(2);
        assertThat(broadcast.sent.get(0).type()).isEqualTo("role-assignments");
        assertThat(projectIds(broadcast.sent.get(0).payload())).containsExactly(projectId.toString());
        assertThat(broadcast.sent.get(1).type()).isEqualTo("user-deleted");
        assertThat(userId(broadcast.sent.get(1).payload())).isEqualTo(userId.value());
    }

    @Test
    void one_hundred_fifty_project_ids_are_split_into_two_messages() {
        FakeBroadcast broadcast = new FakeBroadcast();
        ClusterEventRelay relay = relay(broadcast, event -> {});
        List<ProjectId> ids = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            ids.add(ProjectId.random());
        }

        relay.relayRoleAssignments(ids);

        assertThat(broadcast.sent).hasSize(2);
        assertThat(broadcast.sent.get(0).type()).isEqualTo("role-assignments");
        assertThat(broadcast.sent.get(1).type()).isEqualTo("role-assignments");
        List<String> first = projectIds(broadcast.sent.get(0).payload());
        List<String> second = projectIds(broadcast.sent.get(1).payload());
        assertThat(first).hasSize(100);
        assertThat(second).hasSize(50);
        List<String> expected = ids.stream().map(ProjectId::toString).toList();
        assertThat(first).containsExactlyElementsOf(expected.subList(0, 100));
        assertThat(second).containsExactlyElementsOf(expected.subList(100, 150));
    }

    @Test
    void relayed_events_are_not_sent_again() {
        FakeBroadcast broadcast = new FakeBroadcast();
        List<Object> local = new ArrayList<>();
        AtomicReference<ClusterEventRelay> ref = new AtomicReference<>();
        ApplicationEventPublisher events = event -> {
            local.add(event);
            ClusterEventRelay current = ref.get();
            switch (event) {
                case RoleAssignmentsChanged changed -> current.onRoleAssignments(changed);
                case UserDeleted deleted -> current.onUserDeleted(deleted);
                default -> {
                    // ignore nested types that are not relayed
                }
            }
        };
        ClusterEventRelay relay = relay(broadcast, events);
        ref.set(relay);
        ProjectId projectId = ProjectId.random();
        UserId userId = new UserId("relayed-user");

        relay.onClusterMessage(
                new ClusterMessageReceived("role-assignments", "{\"projectIds\":[\"" + projectId + "\"]}", "other"));
        relay.onClusterMessage(
                new ClusterMessageReceived("user-deleted", "{\"userId\":\"" + userId.value() + "\"}", "other"));

        assertThat(local).containsExactly(new RoleAssignmentsChanged(projectId), new UserDeleted(userId));
        assertThat(broadcast.sent).isEmpty();
    }

    @Test
    void send_failures_are_retried_then_recorded_and_counted() {
        FakeBroadcast broadcast = new FakeBroadcast();
        broadcast.failuresRemaining = 3;
        RecordingSleeper sleeper = new RecordingSleeper();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        ClusterEventRelay relay = new ClusterEventRelay(broadcast, event -> {}, JSON, meters, sleeper, Runnable::run);
        ProjectId projectId = ProjectId.random();

        relay.onRoleAssignments(new RoleAssignmentsChanged(projectId));

        assertThat(broadcast.attempts.get()).isEqualTo(3);
        assertThat(broadcast.sent).isEmpty();
        assertThat(sleeper.sleeps).containsExactly(200L, 200L);
        assertThat(meters.counter("wp.events.relay.send.failures").count()).isEqualTo(1.0);
    }

    @Test
    void received_messages_are_republished_locally() {
        FakeBroadcast broadcast = new FakeBroadcast();
        List<Object> local = new ArrayList<>();
        ClusterEventRelay relay = relay(broadcast, local::add);
        ProjectId first = ProjectId.random();
        ProjectId second = ProjectId.random();
        UserId userId = new UserId("gone");

        relay.onClusterMessage(new ClusterMessageReceived(
                "role-assignments", "{\"projectIds\":[\"" + first + "\",\"" + second + "\"]}", "origin-b"));
        relay.onClusterMessage(
                new ClusterMessageReceived("user-deleted", "{\"userId\":\"" + userId.value() + "\"}", "origin-b"));

        assertThat(local)
                .containsExactly(
                        new RoleAssignmentsChanged(first), new RoleAssignmentsChanged(second), new UserDeleted(userId));
    }

    @Test
    void unknown_cluster_types_are_ignored_and_counted() {
        FakeBroadcast broadcast = new FakeBroadcast();
        List<Object> local = new ArrayList<>();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        ClusterEventRelay relay =
                new ClusterEventRelay(broadcast, local::add, JSON, meters, millis -> {}, Runnable::run);

        relay.onClusterMessage(new ClusterMessageReceived("project-settings", "{}", "other"));

        assertThat(local).isEmpty();
        assertThat(broadcast.sent).isEmpty();
        assertThat(meters.counter("wp.events.relay.unknown").count()).isEqualTo(1.0);
    }

    @Test
    void receive_delivery_failures_are_swallowed() {
        FakeBroadcast broadcast = new FakeBroadcast();
        ClusterEventRelay relay = relay(broadcast, event -> {
            throw new IllegalStateException("local listener failed");
        });

        relay.onClusterMessage(new ClusterMessageReceived(
                "role-assignments", "{\"projectIds\":[\"" + ProjectId.random() + "\"]}", "other"));
        relay.onClusterMessage(new ClusterMessageReceived("user-deleted", "{\"userId\":\"gone\"}", "other"));

        assertThat(broadcast.sent).isEmpty();
    }

    @Test
    void send_succeeds_on_retry_without_counting_a_failure() {
        FakeBroadcast broadcast = new FakeBroadcast();
        broadcast.failuresRemaining = 2;
        RecordingSleeper sleeper = new RecordingSleeper();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        ClusterEventRelay relay = new ClusterEventRelay(broadcast, event -> {}, JSON, meters, sleeper, Runnable::run);
        ProjectId projectId = ProjectId.random();

        relay.onRoleAssignments(new RoleAssignmentsChanged(projectId));

        assertThat(broadcast.attempts.get()).isEqualTo(3);
        assertThat(broadcast.sent).hasSize(1);
        assertThat(sleeper.sleeps).containsExactly(200L, 200L);
        assertThat(meters.counter("wp.events.relay.send.failures").count()).isZero();
    }

    private static ClusterEventRelay relay(ClusterBroadcast broadcast, ApplicationEventPublisher events) {
        return new ClusterEventRelay(broadcast, events, JSON, new SimpleMeterRegistry(), millis -> {}, Runnable::run);
    }

    private static List<String> projectIds(String payload) {
        JsonNode node = JSON.readTree(payload).get("projectIds");
        List<String> ids = new ArrayList<>();
        node.forEach(item -> ids.add(item.asString()));
        return ids;
    }

    private static String userId(String payload) {
        return JSON.readTree(payload).get("userId").asString();
    }

    private static final class FakeBroadcast implements ClusterBroadcast {

        private final List<Sent> sent = new ArrayList<>();
        private final AtomicInteger attempts = new AtomicInteger();
        private int failuresRemaining;

        @Override
        public void publish(String type, String payload) {
            attempts.incrementAndGet();
            if (failuresRemaining > 0) {
                failuresRemaining--;
                throw new IllegalStateException("broadcast failed");
            }
            sent.add(new Sent(type, payload));
        }
    }

    private static final class RecordingSleeper implements ClusterEventRelay.Sleeper {

        private final List<Long> sleeps = new CopyOnWriteArrayList<>();

        @Override
        public void sleep(long millis) {
            sleeps.add(millis);
        }
    }

    private record Sent(String type, String payload) {}
}
