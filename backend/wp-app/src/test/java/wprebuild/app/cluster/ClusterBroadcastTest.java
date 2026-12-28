package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

/**
 * Two ClusterBroadcast / ClusterListener pairs on one PostgreSQL (P10-06, ADR-017 §5).
 */
@Testcontainers
class ClusterBroadcastTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    private HikariDataSource pool;
    private Node a;
    private Node b;

    @BeforeEach
    void nodes() throws Exception {
        pool = pool();
        a = Node.start("instance-a", pool);
        b = Node.start("instance-b", pool);
        waitUntil(() -> a.listener.connected() && b.listener.connected(), Duration.ofSeconds(5));
    }

    @AfterEach
    void stop() {
        if (a != null) {
            a.close();
        }
        if (b != null) {
            b.close();
        }
        if (pool != null) {
            pool.close();
        }
    }

    @Test
    void receiver_gets_the_message_within_two_seconds_and_the_sender_does_not() throws Exception {
        a.broadcast.publish("role-changed", "user-1");

        waitUntil(() -> !b.received().isEmpty(), Duration.ofSeconds(2));

        assertThat(b.received()).containsExactly(new ClusterMessageReceived("role-changed", "user-1", "instance-a"));
        assertThat(a.received()).isEmpty();
        assertThat(a.resumed()).isEmpty();
        assertThat(b.resumed()).isEmpty();
        assertThat(sent(a, "role-changed")).isEqualTo(1.0);
        assertThat(received(b, "role-changed")).isEqualTo(1.0);
        assertThat(received(a, "role-changed")).isZero();
    }

    @Test
    void messages_over_7000_encoded_bytes_are_rejected() {
        String payload = "x".repeat(7000);

        assertThatThrownBy(() -> a.broadcast.publish("big", payload)).isInstanceOf(IllegalArgumentException.class);

        assertThat(sent(a, "big")).isZero();
        assertThat(sendFailures(a)).isZero();
        assertThat(b.received()).isEmpty();
    }

    @Test
    void malformed_notify_is_counted_and_the_next_message_is_still_delivered() throws Exception {
        notifyRaw("not-json");

        waitUntil(() -> handlerErrors(b) >= 1.0, Duration.ofSeconds(2));
        assertThat(b.received()).isEmpty();

        a.broadcast.publish("ok", "payload");

        waitUntil(() -> !b.received().isEmpty(), Duration.ofSeconds(2));
        assertThat(b.received()).containsExactly(new ClusterMessageReceived("ok", "payload", "instance-a"));
        assertThat(handlerErrors(b)).isEqualTo(1.0);
    }

    @Test
    void terminated_listen_connection_reconnects_and_resumes() throws Exception {
        terminateListen("instance-b");

        waitUntil(() -> !b.resumed().isEmpty() && b.listener.connected(), Duration.ofSeconds(15));
        assertThat(reconnects(b)).isGreaterThanOrEqualTo(1.0);

        a.broadcast.publish("after-resume", "ok");

        waitUntil(() -> !b.received().isEmpty(), Duration.ofSeconds(2));
        assertThat(b.received()).containsExactly(new ClusterMessageReceived("after-resume", "ok", "instance-a"));
    }

    @Test
    void listen_connection_is_not_taken_from_hikari() {
        assertThat(a.listener.connected()).isTrue();
        assertThat(b.listener.connected()).isTrue();
        assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
    }

    @Test
    void disabled_cluster_uses_a_noop_broadcast_and_has_no_listener() throws Exception {
        Path dataDir = Files.createTempDirectory("wp-p10-06-disabled-");
        new ApplicationContextRunner()
                .withUserConfiguration(ClusterConfig.class)
                .withPropertyValues("wp.cluster.enabled=false", "wp.data-dir=" + dataDir.toAbsolutePath())
                .run(context -> {
                    assertThat(context).hasSingleBean(ClusterBroadcast.class);
                    assertThat(context).doesNotHaveBean(ClusterListener.class);
                    context.getBean(ClusterBroadcast.class).publish("ignored", "payload");
                });
    }

    private HikariDataSource pool() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(postgres.getJdbcUrl());
        config.setUsername(postgres.getUsername());
        config.setPassword(postgres.getPassword());
        config.setMaximumPoolSize(4);
        config.setPoolName("wp-cluster-broadcast-test");
        return new HikariDataSource(config);
    }

    private void notifyRaw(String payload) throws Exception {
        try (Connection connection = pool.getConnection();
                PreparedStatement statement = connection.prepareStatement("select pg_notify('wp_cluster', ?)")) {
            statement.setString(1, payload);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
            }
        }
    }

    private void terminateListen(String instanceId) throws Exception {
        String applicationName = ClusterListener.applicationName(instanceId);
        waitUntil(
                () -> {
                    try {
                        return terminate(applicationName) > 0;
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                },
                Duration.ofSeconds(5));
    }

    private int terminate(String applicationName) throws Exception {
        try (Connection connection = pool.getConnection();
                PreparedStatement statement = connection.prepareStatement("""
                        select pg_terminate_backend(pid)
                        from pg_stat_activity
                        where application_name = ?
                          and pid <> pg_backend_pid()
                        """)) {
            statement.setString(1, applicationName);
            int terminated = 0;
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    if (rows.getBoolean(1)) {
                        terminated++;
                    }
                }
            }
            return terminated;
        }
    }

    private static double sent(Node node, String type) {
        return count(node.registry
                .find("wp.cluster.broadcast.sent")
                .tag("type", type)
                .counter());
    }

    private static double received(Node node, String type) {
        Counter counter = node.registry
                .find("wp.cluster.broadcast.received")
                .tag("type", type)
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    private static double sendFailures(Node node) {
        return count(node.registry.find("wp.cluster.broadcast.send.failures").counter());
    }

    private static double handlerErrors(Node node) {
        return count(node.registry.find("wp.cluster.broadcast.handler.errors").counter());
    }

    private static double reconnects(Node node) {
        return count(node.registry.find("wp.cluster.broadcast.reconnects").counter());
    }

    private static double count(Counter counter) {
        return counter == null ? 0.0 : counter.count();
    }

    private static void waitUntil(BooleanSupplier condition, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("timed out after " + timeout);
    }

    private static final class Node implements AutoCloseable {

        private final SimpleMeterRegistry registry;
        private final CapturingPublisher events;
        private final ClusterBroadcast broadcast;
        private final ClusterListener listener;

        private Node(
                SimpleMeterRegistry registry,
                CapturingPublisher events,
                ClusterBroadcast broadcast,
                ClusterListener listener) {
            this.registry = registry;
            this.events = events;
            this.broadcast = broadcast;
            this.listener = listener;
        }

        static Node start(String instanceId, DataSource dataSource) {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            ClusterMeters meters = new ClusterMeters(registry);
            CapturingPublisher events = new CapturingPublisher();
            ClusterBroadcast broadcast = new JdbcClusterBroadcast(dataSource, instanceId, meters, JSON);
            ClusterListener listener = new ClusterListener(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword(), instanceId, events, meters);
            listener.start();
            return new Node(registry, events, broadcast, listener);
        }

        List<ClusterMessageReceived> received() {
            return events.events.stream()
                    .filter(ClusterMessageReceived.class::isInstance)
                    .map(ClusterMessageReceived.class::cast)
                    .toList();
        }

        List<ClusterNotificationsResumed> resumed() {
            return events.events.stream()
                    .filter(ClusterNotificationsResumed.class::isInstance)
                    .map(ClusterNotificationsResumed.class::cast)
                    .toList();
        }

        @Override
        public void close() {
            listener.stop();
        }
    }

    private static final class CapturingPublisher implements ApplicationEventPublisher {

        private final List<Object> events = new CopyOnWriteArrayList<>();

        @Override
        public void publishEvent(Object event) {
            events.add(event);
        }
    }
}
