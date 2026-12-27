package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;

@DatabaseTest
class ProjectLeasesTest {

    private static final Duration TTL = Duration.ofSeconds(2);

    private final DataSource dataSource;
    private final JdbcClient jdbc;

    private JdbcProjectLeases first;
    private JdbcProjectLeases second;

    ProjectLeasesTest(DataSource dataSource, JdbcClient jdbc) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void leases() {
        first = new JdbcProjectLeases(dataSource, "instance-a", TTL);
        second = new JdbcProjectLeases(dataSource, "instance-b", TTL);
        first.register("http://a.example");
        second.register("http://b.example");
    }

    @Test
    void acquire_of_an_idle_project_returns_epoch_1() {
        ProjectId projectId = ProjectId.random();

        OptionalLong epoch = first.tryAcquire(projectId).value();

        assertThat(epoch).hasValue(1);
    }

    @Test
    void second_instance_fails_before_expiry_and_succeeds_after_with_epoch_plus_one() throws Exception {
        ProjectId projectId = ProjectId.random();
        assertThat(first.tryAcquire(projectId).value()).hasValue(1);

        assertThat(second.tryAcquire(projectId).value()).isEmpty();
        JdbcProjectLeases.Holder holder = second.findHolder(projectId).orElseThrow();
        assertThat(holder.instanceId()).isEqualTo("instance-a");
        assertThat(holder.baseUrl()).isEqualTo("http://a.example");

        waitUntilExpired(projectId);
        assertThat(second.tryAcquire(projectId).value()).hasValue(2);
    }

    @Test
    void release_keeps_the_row_and_the_same_instance_acquires_epoch_plus_one() {
        ProjectId projectId = ProjectId.random();
        assertThat(first.tryAcquire(projectId).value()).hasValue(1);

        first.release(projectId, 1);

        assertThat(rowCount(projectId)).isEqualTo(1);
        assertThat(first.tryAcquire(projectId).value()).hasValue(2);
    }

    @Test
    void batch_renew_returns_only_still_held_projects() {
        ProjectId held = ProjectId.random();
        ProjectId other = ProjectId.random();
        assertThat(first.tryAcquire(held).value()).hasValue(1);
        assertThat(second.tryAcquire(other).value()).hasValue(1);

        Set<ProjectId> renewed = first.renew(
                        List.of(new JdbcProjectLeases.HeldLease(held, 1), new JdbcProjectLeases.HeldLease(other, 1)))
                .value();

        assertThat(renewed).containsExactly(held);
    }

    @Test
    void expiry_uses_database_time() throws Exception {
        ProjectId projectId = ProjectId.random();
        assertThat(first.tryAcquire(projectId).value()).hasValue(1);
        assertThat(second.tryAcquire(projectId).value()).isEmpty();

        waitUntilExpired(projectId);

        assertThat(second.tryAcquire(projectId).value()).hasValue(2);
    }

    private void waitUntilExpired(ProjectId projectId) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        while (System.nanoTime() < deadline) {
            Boolean expired = jdbc.sql("select expires_at < now() from project_leases where project_id = ?")
                    .param(projectId.value())
                    .query(Boolean.class)
                    .optional()
                    .orElse(true);
            if (Boolean.TRUE.equals(expired)) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("lease did not expire: " + projectId);
    }

    private int rowCount(ProjectId projectId) {
        return jdbc.sql("select count(*) from project_leases where project_id = ?")
                .param(projectId.value())
                .query(Integer.class)
                .single();
    }
}
