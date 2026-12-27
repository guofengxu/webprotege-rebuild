package wprebuild.app.ontology;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import wprebuild.app.access.AccessService;
import wprebuild.app.access.Action;
import wprebuild.app.cluster.ClusterMeters;
import wprebuild.app.cluster.ClusterProjectOwnership;
import wprebuild.app.cluster.JdbcProjectLeases;
import wprebuild.app.cluster.LeaseAppendFence;
import wprebuild.app.revision.JdbcRevisionLog;
import wprebuild.app.revision.ProjectFencedException;
import wprebuild.app.revision.RevisionCommitOutbox;
import wprebuild.app.support.DatabaseTest;
import wprebuild.app.support.TestData;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.codec.OfnLineChangeCodec;
import wprebuild.kernel.codec.OfnZipSnapshotCodec;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.revision.InMemorySnapshotStore;
import wprebuild.kernel.runtime.ChangeContext;
import wprebuild.kernel.runtime.ChangeListGenerator;
import wprebuild.kernel.runtime.GeneratedChanges;

@DatabaseTest
class StaleOwnerFenceTest {

    private static final UserId USER = UserId.SYSTEM;

    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;
    private final OfnLineChangeCodec codec;
    private final RevisionCommitOutbox outbox;
    private final TransactionTemplate transactions;
    private final TestData data;
    private final RuntimeProperties properties;
    private final AccessService access = allowCreates();

    StaleOwnerFenceTest(
            DataSource dataSource,
            JdbcClient jdbc,
            JdbcTemplate jdbcTemplate,
            OfnLineChangeCodec codec,
            RevisionCommitOutbox outbox,
            PlatformTransactionManager tx,
            RuntimeProperties properties) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
        this.codec = codec;
        this.outbox = outbox;
        this.transactions = new TransactionTemplate(tx);
        this.data = new TestData(jdbc);
        this.properties = properties;
    }

    @Test
    void stale_owner_write_is_fenced_memory_is_unchanged_and_revisions_stay_contiguous() {
        ProjectId projectId = ProjectId.random();
        data.insertProject(projectId, USER);
        Instance a = instance("stale-a");
        Instance b = instance("stale-b");

        ProjectHandle handleA = a.registry.get(projectId);
        transactions.executeWithoutResult(status -> handleA.pipeline().apply(USER, declare(1)));
        long headAfterA = handleA.runtime().head().value();
        assertThat(headAfterA).isEqualTo(1);

        jdbc.sql("update project_leases set expires_at = now() - interval '1 second' where project_id = ?")
                .param(projectId.value())
                .update();
        ProjectHandle handleB = b.registry.get(projectId);
        transactions.executeWithoutResult(status -> handleB.pipeline().apply(USER, declare(2)));
        assertThat(handleB.runtime().head().value()).isEqualTo(2);

        assertThatThrownBy(() -> transactions.executeWithoutResult(
                        status -> handleA.pipeline().apply(USER, declare(3))))
                .isInstanceOf(ProjectFencedException.class);
        assertThat(handleA.runtime().head().value()).isEqualTo(headAfterA);
        assertThat(handleA.runtime().isCorrupted()).isFalse();

        a.registry.evict(projectId);
        assertThat(a.registry.peek(projectId)).isEmpty();
        assertThat(revisions(projectId)).containsExactly(1L, 2L);
    }

    private Instance instance(String instanceId) {
        JdbcProjectLeases leases = new JdbcProjectLeases(dataSource, instanceId, Duration.ofSeconds(30));
        ClusterMeters meters = new ClusterMeters(new SimpleMeterRegistry());
        ClusterProjectOwnership ownership =
                new ClusterProjectOwnership(leases, Duration.ofSeconds(25), System::nanoTime, meters);
        ApplicationEventPublisher events = event -> {};
        LeaseAppendFence fence = new LeaseAppendFence(jdbc, ownership, instanceId, events, Runnable::run, meters);
        JdbcRevisionLog log = new JdbcRevisionLog(jdbc, jdbcTemplate, codec, outbox, fence);
        ProjectRuntimeFactory factory = new ProjectRuntimeFactory(
                log,
                new InMemorySnapshotStore(),
                new OfnZipSnapshotCodec(),
                new DefaultProjectSettingsProvider(),
                access,
                events,
                Runnable::run,
                properties);
        ProjectRuntimeRegistry registry = ProjectRuntimeRegistry.withLoader(
                factory::create,
                properties,
                com.github.benmanes.caffeine.cache.Ticker.systemTicker(),
                new SimpleMeterRegistry(),
                ownership,
                true);
        return new Instance(registry);
    }

    private List<Long> revisions(ProjectId projectId) {
        return jdbc.sql("select rev_no from revisions where project_id = ? order by rev_no")
                .param(projectId.value())
                .query(Long.class)
                .list();
    }

    private static ChangeListGenerator<String> declare(int ontology) {
        List<OntologyChange> changes =
                List.of(new DeclareOntology(OntologyKey.of(ontology), Optional.empty(), Optional.empty()));
        return new ChangeListGenerator<>() {
            @Override
            public GeneratedChanges<String> generate(ChangeContext context) {
                return new GeneratedChanges<>(changes, "ok");
            }
        };
    }

    private static AccessService allowCreates() {
        AccessService access = mock(AccessService.class);
        lenient()
                .when(access.can(any(UserId.class), any(ProjectId.class), any(Action.class)))
                .thenReturn(true);
        return access;
    }

    private record Instance(ProjectRuntimeRegistry registry) {}
}
