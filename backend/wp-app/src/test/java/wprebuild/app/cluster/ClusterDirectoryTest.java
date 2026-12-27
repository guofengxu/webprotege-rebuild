package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;

/**
 * Forward-target lookup skips expired, draining, stale, and local holders (P10-03).
 *
 * <p>GateGuard facts: Surefire {@code ClusterDirectoryTest} via
 * tasks/P10/P10-03-project-request-forwarding.md lines 41 and 63; Glob found no ClusterDirectoryTest;
 * Testcontainers PostgreSQL only; user asked {@code 完成 P10-03}.
 */
@DatabaseTest
class ClusterDirectoryTest {

    private static final Duration TTL = Duration.ofSeconds(30);
    private static final String SELF = "instance-self";
    private static final String OWNER = "instance-owner";

    private final DataSource dataSource;
    private final JdbcClient jdbc;

    private CountingDataSource counting;
    private ClusterDirectory directory;
    private JdbcProjectLeases ownerLeases;
    private JdbcProjectLeases selfLeases;

    ClusterDirectoryTest(DataSource dataSource, JdbcClient jdbc) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void directory() {
        counting = new CountingDataSource(dataSource);
        directory = new ClusterDirectory(counting, SELF, TTL);
        ownerLeases = new JdbcProjectLeases(dataSource, OWNER, TTL);
        selfLeases = new JdbcProjectLeases(dataSource, SELF, TTL);
        ownerLeases.register("http://owner.example");
        selfLeases.register("http://self.example");
    }

    @Test
    void expired_lease_is_empty() {
        ProjectId projectId = ProjectId.random();
        assertThat(ownerLeases.tryAcquire(projectId).value()).hasValue(1);
        jdbc.sql("update project_leases set expires_at = now() - interval '1 second' where project_id = ?")
                .param(projectId.value())
                .update();

        assertThat(directory.forwardTarget(projectId)).isEmpty();
    }

    @Test
    void stale_heartbeat_is_empty() {
        ProjectId projectId = ProjectId.random();
        assertThat(ownerLeases.tryAcquire(projectId).value()).hasValue(1);
        jdbc.sql("update cluster_instances set heartbeat_at = now() - interval '31 seconds' where instance_id = ?")
                .param(OWNER)
                .update();

        assertThat(directory.forwardTarget(projectId)).isEmpty();
    }

    @Test
    void draining_holder_is_empty() {
        ProjectId projectId = ProjectId.random();
        assertThat(ownerLeases.tryAcquire(projectId).value()).hasValue(1);
        ownerLeases.markDraining();

        assertThat(directory.forwardTarget(projectId)).isEmpty();
    }

    @Test
    void local_holder_is_empty() {
        ProjectId projectId = ProjectId.random();
        assertThat(selfLeases.tryAcquire(projectId).value()).hasValue(1);

        assertThat(directory.forwardTarget(projectId)).isEmpty();
    }

    @Test
    void live_remote_holder_is_returned() {
        ProjectId projectId = ProjectId.random();
        assertThat(ownerLeases.tryAcquire(projectId).value()).hasValue(1);

        Optional<ClusterDirectory.Holder> holder = directory.forwardTarget(projectId);

        assertThat(holder).isPresent();
        assertThat(holder.get().instanceId()).isEqualTo(OWNER);
        assertThat(holder.get().address()).isEqualTo("http://owner.example");
        assertThat(holder.get().remaining().toSeconds()).isGreaterThan(0);
    }

    @Test
    void repeated_lookup_within_one_second_runs_one_statement() {
        ProjectId projectId = ProjectId.random();
        assertThat(ownerLeases.tryAcquire(projectId).value()).hasValue(1);
        counting.reset();

        assertThat(directory.forwardTarget(projectId)).isPresent();
        assertThat(directory.forwardTarget(projectId)).isPresent();

        assertThat(counting.statements()).isEqualTo(1);
    }

    @Test
    void query_failure_returns_empty() throws Exception {
        DataSource broken = mock(DataSource.class);
        when(broken.getConnection()).thenThrow(new SQLException("lookup failed"));
        ClusterDirectory failing = new ClusterDirectory(broken, SELF, TTL);
        ProjectId projectId = ProjectId.random();

        assertThat(failing.forwardTarget(projectId)).isEmpty();
        assertThat(failing.forwardTarget(projectId)).isEmpty();
        verify(broken, times(2)).getConnection();
    }

    private static final class CountingDataSource extends DelegatingDataSource {

        private final AtomicInteger statements = new AtomicInteger();

        private CountingDataSource(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            return proxy(super.getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return proxy(super.getConnection(username, password));
        }

        private Connection proxy(Connection connection) {
            return (Connection) Proxy.newProxyInstance(
                    connection.getClass().getClassLoader(),
                    new Class<?>[] {Connection.class},
                    (proxy, method, args) -> {
                        if (method.getName().startsWith("prepareStatement")
                                || method.getName().equals("createStatement")) {
                            statements.incrementAndGet();
                        }
                        return method.invoke(connection, args);
                    });
        }

        private int statements() {
            return statements.get();
        }

        private void reset() {
            statements.set(0);
        }
    }
}
