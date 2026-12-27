package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import wprebuild.app.revision.JdbcRevisionLog;
import wprebuild.app.revision.ProjectFencedException;
import wprebuild.app.revision.RevisionCommitOutbox;
import wprebuild.app.support.DatabaseTest;
import wprebuild.app.support.TestData;
import wprebuild.kernel.codec.OfnLineChangeCodec;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.revision.Revision;

@DatabaseTest
class LeaseAppendFenceTest {

    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;
    private final OfnLineChangeCodec codec;
    private final RevisionCommitOutbox outbox;
    private final TransactionTemplate transactions;
    private final TestData data;

    LeaseAppendFenceTest(
            DataSource dataSource,
            JdbcClient jdbc,
            JdbcTemplate jdbcTemplate,
            OfnLineChangeCodec codec,
            RevisionCommitOutbox outbox,
            PlatformTransactionManager tx) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
        this.codec = codec;
        this.outbox = outbox;
        this.transactions = new TransactionTemplate(tx);
        this.data = new TestData(jdbc);
    }

    @Test
    void append_succeeds_with_a_valid_lease() {
        Fixture fixture = fixture("owner-a");
        data.insertProject(fixture.projectId, UserId.SYSTEM);
        fixture.ownership.acquire(fixture.projectId);

        transactions.executeWithoutResult(
                status -> fixture.log.append(fixture.projectId, RevisionNumber.ZERO, revision(1)));

        assertThat(revisionCount(fixture.projectId)).isEqualTo(1);
    }

    @Test
    void append_is_rejected_after_another_instance_takes_the_lease() {
        Fixture owner = fixture("owner-a");
        data.insertProject(owner.projectId, UserId.SYSTEM);
        owner.ownership.acquire(owner.projectId);
        transactions.executeWithoutResult(
                status -> owner.log.append(owner.projectId, RevisionNumber.ZERO, revision(1)));

        jdbc.sql("update project_leases set expires_at = now() - interval '1 second' where project_id = ?")
                .param(owner.projectId.value())
                .update();
        JdbcProjectLeases other = new JdbcProjectLeases(dataSource, "owner-b", Duration.ofSeconds(30));
        assertThat(other.tryAcquire(owner.projectId).value()).hasValue(2);

        assertThatThrownBy(() -> transactions.executeWithoutResult(
                        status -> owner.log.append(owner.projectId, RevisionNumber.of(1), revision(2))))
                .isInstanceOf(ProjectFencedException.class);
        assertThat(revisionCount(owner.projectId)).isEqualTo(1);
        assertThat(owner.ownership.heldEpoch(owner.projectId)).isEmpty();
    }

    @Test
    void acquire_waits_while_a_transaction_holds_the_share_lock() throws Exception {
        Fixture owner = fixture("owner-a");
        owner.ownership.acquire(owner.projectId);
        CountDownLatch inFence = new CountDownLatch(1);
        AtomicReference<Long> waited = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread waiter = Thread.ofVirtual().start(() -> {
            try {
                if (!inFence.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("fence did not start");
                }
                long started = System.nanoTime();
                JdbcProjectLeases other = new JdbcProjectLeases(dataSource, "owner-b", Duration.ofSeconds(30));
                jdbc.sql("update project_leases set expires_at = now() - interval '1 second' where project_id = ?")
                        .param(owner.projectId.value())
                        .update();
                other.tryAcquire(owner.projectId);
                waited.set(System.nanoTime() - started);
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        });

        transactions.executeWithoutResult(status -> {
            owner.fence.check(owner.projectId);
            inFence.countDown();
            try {
                Thread.sleep(150);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        });
        waiter.join(TimeUnit.SECONDS.toMillis(10));
        assertThat(failure.get()).isNull();
        assertThat(waited.get()).isNotNull().isGreaterThan(Duration.ofMillis(50).toNanos());
    }

    private Fixture fixture(String instanceId) {
        JdbcProjectLeases leases = new JdbcProjectLeases(dataSource, instanceId, Duration.ofSeconds(30));
        ClusterMeters meters = new ClusterMeters(new SimpleMeterRegistry());
        ClusterProjectOwnership ownership =
                new ClusterProjectOwnership(leases, Duration.ofSeconds(25), System::nanoTime, meters);
        ApplicationEventPublisher events = event -> {};
        LeaseAppendFence fence = new LeaseAppendFence(jdbc, ownership, instanceId, events, Runnable::run, meters);
        JdbcRevisionLog log = new JdbcRevisionLog(jdbc, jdbcTemplate, codec, outbox, fence);
        return new Fixture(ProjectId.random(), ownership, fence, log);
    }

    private int revisionCount(ProjectId projectId) {
        return jdbc.sql("select count(*) from revisions where project_id = ?")
                .param(projectId.value())
                .query(Integer.class)
                .single();
    }

    private static Revision revision(long number) {
        return new Revision(
                RevisionNumber.of(number),
                UserId.SYSTEM,
                Instant.parse("2026-01-01T00:00:00Z"),
                "r" + number,
                List.of());
    }

    private record Fixture(
            ProjectId projectId, ClusterProjectOwnership ownership, LeaseAppendFence fence, JdbcRevisionLog log) {}
}
