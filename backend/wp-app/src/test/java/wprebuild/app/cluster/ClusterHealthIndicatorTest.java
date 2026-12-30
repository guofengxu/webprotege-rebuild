package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.health.contributor.Status;

/**
 * Cluster readiness indicator (P10-10).
 *
 * <p>GateGuard facts: Surefire {@code ClusterHealthIndicatorTest} via
 * tasks/P10/P10-10-actuator-health-drain.md lines 36 and 54; Glob found none; no data files; user
 * asked {@code 完成 P10-10-actuator-health-drain}.
 */
class ClusterHealthIndicatorTest {

    private final DrainState drain = new DrainState();
    private final LeaseKeeper keeper = mock(LeaseKeeper.class);
    private final ClusterListener listener = mock(ClusterListener.class);
    private final List<Object> events = new ArrayList<>();
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void attachLog() {
        logs = new ListAppender<>();
        logs.start();
        logger().addAppender(logs);
        when(keeper.isRunning()).thenReturn(true);
        when(keeper.localValidityExpired()).thenReturn(false);
        when(listener.connected()).thenReturn(true);
    }

    @AfterEach
    void detachLog() {
        logger().detachAppender(logs);
    }

    @Test
    void single_instance_is_up() {
        ClusterHealthIndicator indicator = indicator(false);

        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
        assertThat(warnMessages()).isEmpty();
    }

    @Test
    void healthy_cluster_is_up() {
        ClusterHealthIndicator indicator = indicator(true);

        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
        assertThat(warnMessages()).isEmpty();
    }

    @Test
    void draining_is_out_of_service_and_refuses_traffic() {
        ClusterHealthIndicator indicator = indicator(true);

        drain.enter();

        assertThat(indicator.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(events).hasSize(1);
        assertThat(events.get(0)).isInstanceOf(AvailabilityChangeEvent.class);
        assertThat(((AvailabilityChangeEvent<?>) events.get(0)).getState()).isEqualTo(ReadinessState.REFUSING_TRAFFIC);
        assertThat(warnMessages()).hasSize(1);
        assertThat(warnMessages().get(0)).containsIgnoringCase("drain");
    }

    @Test
    void not_started_keeper_is_out_of_service() {
        ClusterHealthIndicator indicator = indicator(true);
        when(keeper.isRunning()).thenReturn(false);

        assertThat(indicator.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(warnMessages()).hasSize(1);
        assertThat(warnMessages().get(0)).containsIgnoringCase("start");
    }

    @Test
    void expired_local_validity_is_out_of_service() {
        ClusterHealthIndicator indicator = indicator(true);
        when(keeper.localValidityExpired()).thenReturn(true);

        assertThat(indicator.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(warnMessages()).hasSize(1);
        assertThat(warnMessages().get(0)).containsIgnoringCase("local");
    }

    @Test
    void disconnected_listener_is_out_of_service() {
        ClusterHealthIndicator indicator = indicator(true);
        when(listener.connected()).thenReturn(false);

        assertThat(indicator.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(warnMessages()).hasSize(1);
        assertThat(warnMessages().get(0)).containsIgnoringCase("listen");
    }

    @Test
    void status_changes_log_warn_once_each() {
        ClusterHealthIndicator indicator = indicator(true);
        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);

        when(listener.connected()).thenReturn(false);
        assertThat(indicator.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(indicator.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);

        when(listener.connected()).thenReturn(true);
        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);

        when(keeper.localValidityExpired()).thenReturn(true);
        assertThat(indicator.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(indicator.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);

        assertThat(warnMessages()).hasSize(3);
    }

    private ClusterHealthIndicator indicator(boolean enabled) {
        return new ClusterHealthIndicator(properties(enabled), drain, keeper, listener, events::add);
    }

    private List<String> warnMessages() {
        return logs.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private static Logger logger() {
        return (Logger) LoggerFactory.getLogger(ClusterHealthIndicator.class);
    }

    private static ClusterProperties properties(boolean enabled) {
        return new ClusterProperties(
                enabled,
                enabled ? "http://127.0.0.1:8080" : null,
                Duration.ofSeconds(30),
                Duration.ofSeconds(10),
                Duration.ofSeconds(5),
                Duration.ofSeconds(5),
                Duration.ofSeconds(2),
                Duration.ofSeconds(120),
                Duration.ofSeconds(60));
    }
}
