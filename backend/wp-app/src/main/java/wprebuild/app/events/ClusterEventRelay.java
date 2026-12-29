package wprebuild.app.events;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.RoleAssignmentsChanged;
import wprebuild.app.access.UserDeleted;
import wprebuild.app.cluster.ClusterBroadcast;
import wprebuild.app.cluster.ClusterMessageReceived;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Relays role-assignment and user-deleted events across instances (P10-07, ADR-017 §5).
 *
 * <p>Relayed republish uses a thread-local mark so Spring's synchronous {@code @EventListener}
 * handlers skip {@link ClusterBroadcast#publish} without changing access event signatures.
 *
 * <p>GateGuard facts: {@code EventsConfig} bean; {@code ClusterEventRelayTest} (constructs and
 * calls listeners); {@code RoleChangeFanOutTest} via the Spring context; Glob found no
 * ClusterEventRelay.java; no production data files; user asked {@code 完成 P10-07}.
 */
@Component
@ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "true")
public final class ClusterEventRelay {

    static final String TYPE_ROLE_ASSIGNMENTS = "role-assignments";
    static final String TYPE_USER_DELETED = "user-deleted";
    static final int MAX_PROJECT_IDS = 100;
    static final long RETRY_SLEEP_MILLIS = 200;

    private static final Logger log = LoggerFactory.getLogger(ClusterEventRelay.class);
    private static final int MAX_ATTEMPTS = 3;
    private static final ThreadLocal<Boolean> RELAYED = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private final ClusterBroadcast broadcast;
    private final ApplicationEventPublisher events;
    private final JsonMapper json;
    private final Sleeper sleeper;
    private final Counter sendFailures;
    private final Counter unknown;

    @Autowired
    public ClusterEventRelay(
            ClusterBroadcast broadcast,
            ApplicationEventPublisher events,
            JsonMapper json,
            ObjectProvider<MeterRegistry> meters) {
        this(broadcast, events, json, meters.getIfAvailable(SimpleMeterRegistry::new), ClusterEventRelay::park);
    }

    ClusterEventRelay(
            ClusterBroadcast broadcast,
            ApplicationEventPublisher events,
            JsonMapper json,
            MeterRegistry meters,
            Sleeper sleeper) {
        this.broadcast = Objects.requireNonNull(broadcast, "broadcast");
        this.events = Objects.requireNonNull(events, "events");
        this.json = Objects.requireNonNull(json, "json");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
        Objects.requireNonNull(meters, "meters");
        this.sendFailures = Counter.builder("wp.events.relay.send.failures").register(meters);
        this.unknown = Counter.builder("wp.events.relay.unknown").register(meters);
    }

    @EventListener
    void onRoleAssignments(RoleAssignmentsChanged event) {
        Objects.requireNonNull(event, "event");
        if (relayed()) {
            return;
        }
        relayRoleAssignments(List.of(event.projectId()));
    }

    @EventListener
    void onUserDeleted(UserDeleted event) {
        Objects.requireNonNull(event, "event");
        if (relayed()) {
            return;
        }
        relayUserDeleted(event.userId());
    }

    @EventListener
    void onClusterMessage(ClusterMessageReceived message) {
        Objects.requireNonNull(message, "message");
        switch (message.type()) {
            case TYPE_ROLE_ASSIGNMENTS -> receiveRoleAssignments(message.payload());
            case TYPE_USER_DELETED -> receiveUserDeleted(message.payload());
            default -> unknown.increment();
        }
    }

    void relayRoleAssignments(List<ProjectId> projectIds) {
        Objects.requireNonNull(projectIds, "project ids");
        List<ProjectId> ids = List.copyOf(projectIds);
        for (int from = 0; from < ids.size(); from += MAX_PROJECT_IDS) {
            int to = Math.min(from + MAX_PROJECT_IDS, ids.size());
            List<ProjectId> chunk = ids.subList(from, to);
            String payload = encode(new RoleAssignmentsPayload(
                    chunk.stream().map(ProjectId::toString).toList()));
            publishWithRetry(TYPE_ROLE_ASSIGNMENTS, payload, idsOf(chunk));
        }
    }

    private void relayUserDeleted(UserId userId) {
        String payload = encode(new UserDeletedPayload(userId.value()));
        publishWithRetry(TYPE_USER_DELETED, payload, userId.value());
    }

    private void receiveRoleAssignments(String payload) {
        JsonNode root = parseObject(payload, TYPE_ROLE_ASSIGNMENTS);
        if (root == null) {
            return;
        }
        JsonNode ids = root.get("projectIds");
        if (ids == null || !ids.isArray()) {
            log.error("failed to decode {} payload: missing projectIds", TYPE_ROLE_ASSIGNMENTS);
            return;
        }
        List<ProjectId> projectIds = new ArrayList<>();
        for (JsonNode item : ids) {
            if (item == null || !item.isString()) {
                log.error("failed to decode {} payload: project id is not a string", TYPE_ROLE_ASSIGNMENTS);
                return;
            }
            try {
                projectIds.add(ProjectId.of(item.asString()));
            } catch (RuntimeException ex) {
                log.error("failed to decode {} payload: {}", TYPE_ROLE_ASSIGNMENTS, ex.getMessage());
                return;
            }
        }
        republish(() -> {
            for (ProjectId projectId : projectIds) {
                events.publishEvent(new RoleAssignmentsChanged(projectId));
            }
        });
    }

    private void receiveUserDeleted(String payload) {
        JsonNode root = parseObject(payload, TYPE_USER_DELETED);
        if (root == null) {
            return;
        }
        JsonNode userId = root.get("userId");
        if (userId == null || !userId.isString()) {
            log.error("failed to decode {} payload: missing userId", TYPE_USER_DELETED);
            return;
        }
        UserId id;
        try {
            id = new UserId(userId.asString());
        } catch (RuntimeException ex) {
            log.error("failed to decode {} payload: {}", TYPE_USER_DELETED, ex.getMessage());
            return;
        }
        republish(() -> events.publishEvent(new UserDeleted(id)));
    }

    private JsonNode parseObject(String payload, String type) {
        try {
            JsonNode node = json.readTree(payload);
            if (node == null || !node.isObject()) {
                log.error("failed to decode {} payload: not a JSON object", type);
                return null;
            }
            return node;
        } catch (RuntimeException ex) {
            log.error("failed to decode {} payload", type, ex);
            return null;
        }
    }

    private String encode(Object payload) {
        try {
            return json.writeValueAsString(payload);
        } catch (JacksonException ex) {
            throw new IllegalArgumentException("cluster relay payload could not be encoded", ex);
        }
    }

    private void publishWithRetry(String type, String payload, String id) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            if (attempt > 1) {
                sleeper.sleep(RETRY_SLEEP_MILLIS);
            }
            try {
                broadcast.publish(type, payload);
                return;
            } catch (RuntimeException ex) {
                last = ex;
            }
        }
        log.error("failed to relay {} {}", type, id, last);
        sendFailures.increment();
    }

    private static void republish(Runnable action) {
        RELAYED.set(Boolean.TRUE);
        try {
            action.run();
        } finally {
            RELAYED.remove();
        }
    }

    private static boolean relayed() {
        return Boolean.TRUE.equals(RELAYED.get());
    }

    private static String idsOf(List<ProjectId> chunk) {
        return String.join(",", chunk.stream().map(ProjectId::toString).toList());
    }

    private static void park(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while retrying cluster relay", ex);
        }
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis);
    }

    private record RoleAssignmentsPayload(List<String> projectIds) {}

    private record UserDeletedPayload(String userId) {}
}
