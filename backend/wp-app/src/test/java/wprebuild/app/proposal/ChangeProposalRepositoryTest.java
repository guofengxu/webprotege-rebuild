package wprebuild.app.proposal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

@DatabaseTest
class ChangeProposalRepositoryTest {

    private final ChangeProposalRepository proposals;
    private final JdbcClient jdbc;
    private final JsonMapper json;

    private ProjectId projectId;
    private final UserId proposer = new UserId("proposer");

    ChangeProposalRepositoryTest(ChangeProposalRepository proposals, JdbcClient jdbc, JsonMapper json) {
        this.proposals = proposals;
        this.jdbc = jdbc;
        this.json = json;
    }

    @BeforeEach
    void seedProject() {
        String userId = "proposal-" + UUID.randomUUID();
        projectId = ProjectId.random();
        jdbc.sql("insert into users (user_id, display_name) values (?, ?)")
                .param(userId)
                .param("Proposal Tester")
                .update();
        jdbc.sql("""
                        insert into projects (
                            project_id, display_name, owner, created_at, created_by, modified_at, modified_by
                        ) values (?, 'Proposals', ?, now(), ?, now(), ?)
                        """)
                .param(projectId.value())
                .param(userId)
                .param(userId)
                .param(userId)
                .update();
    }

    @Test
    void table_exists_after_migration() {
        List<String> tables = jdbc.sql("""
                        select table_name
                        from information_schema.tables
                        where table_schema = 'public'
                          and table_type = 'BASE TABLE'
                          and table_name = 'change_proposal'
                        """).query(String.class).list();
        assertThat(tables).containsExactly("change_proposal");
    }

    @Test
    void insert_then_find_round_trips_arguments_and_pending_status() {
        ObjectNode arguments = json.createObjectNode();
        arguments.put("entityType", "CLASS");
        arguments.putArray("names").add("Box");
        UUID id = UUID.randomUUID();
        UUID apiKeyId = UUID.randomUUID();
        ChangeProposal stored = proposals.insert(
                id,
                projectId,
                proposer,
                apiKeyId,
                "propose_create_entities",
                arguments,
                "创建 1 个类：「Box」",
                "note",
                0,
                Duration.ofHours(24));
        ChangeProposal loaded = proposals.find(projectId, id).orElseThrow();
        assertThat(loaded.proposalId()).isEqualTo(id);
        assertThat(loaded.status()).isEqualTo(ProposalStatus.PENDING);
        assertThat(loaded.apiKeyId()).isEqualTo(apiKeyId);
        assertThat(loaded.claimedAt()).isNull();
        assertThat(loaded.description()).isEqualTo("note");
        assertThat(loaded.baseRevision()).isZero();
        assertThat(loaded.arguments().path("entityType").asString()).isEqualTo("CLASS");
        assertThat(loaded.expiresAt()).isAfter(stored.createdAt());
        assertThat(loaded.proposerId()).isEqualTo(proposer);
    }

    @Test
    void concurrent_claim_succeeds_once() throws Exception {
        ChangeProposal stored = insertPending();
        int threads = 10;
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger wins = new AtomicInteger();
            List<Future<?>> jobs = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                jobs.add(pool.submit(() -> {
                    start.await();
                    if (proposals.claim(projectId, stored.proposalId())) {
                        wins.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> job : jobs) {
                job.get(10, TimeUnit.SECONDS);
            }
            assertThat(wins.get()).isEqualTo(1);
        }
        assertThat(proposals.find(projectId, stored.proposalId()).orElseThrow().status())
                .isEqualTo(ProposalStatus.EXECUTING);
    }

    @Test
    void expired_proposal_cannot_be_claimed() {
        ChangeProposal stored = insertPending();
        jdbc.sql("update change_proposal set expires_at = now() - interval '1 second' where proposal_id = ?")
                .param(stored.proposalId())
                .update();
        assertThat(proposals.expired(projectId, stored.proposalId())).isTrue();
        assertThat(proposals.claim(projectId, stored.proposalId())).isFalse();
        assertThat(proposals.find(projectId, stored.proposalId()).orElseThrow().status())
                .isEqualTo(ProposalStatus.PENDING);
    }

    @Test
    void release_allows_claim_again() {
        ChangeProposal stored = insertPending();
        assertThat(proposals.claim(projectId, stored.proposalId())).isTrue();
        assertThat(proposals.release(projectId, stored.proposalId())).isTrue();
        assertThat(proposals.find(projectId, stored.proposalId()).orElseThrow().status())
                .isEqualTo(ProposalStatus.PENDING);
        assertThat(proposals.find(projectId, stored.proposalId()).orElseThrow().claimedAt())
                .isNull();
        assertThat(proposals.claim(projectId, stored.proposalId())).isTrue();
    }

    @Test
    void mark_applied_is_ignored_unless_executing() {
        ChangeProposal stored = insertPending();
        UserId editor = new UserId("editor");
        assertThat(proposals.markApplied(projectId, stored.proposalId(), 3, editor))
                .isFalse();
        assertThat(proposals.find(projectId, stored.proposalId()).orElseThrow().status())
                .isEqualTo(ProposalStatus.PENDING);
        assertThat(proposals.claim(projectId, stored.proposalId())).isTrue();
        assertThat(proposals.markApplied(projectId, stored.proposalId(), 3, editor))
                .isTrue();
        ChangeProposal applied = proposals.find(projectId, stored.proposalId()).orElseThrow();
        assertThat(applied.status()).isEqualTo(ProposalStatus.APPLIED);
        assertThat(applied.revNo()).isEqualTo(3L);
        assertThat(applied.decidedBy()).isEqualTo(editor);
        assertThat(proposals.markApplied(projectId, stored.proposalId(), 4, editor))
                .isFalse();
    }

    private ChangeProposal insertPending() {
        ObjectNode arguments = json.createObjectNode();
        arguments.put("entityType", "CLASS");
        arguments.putArray("names").add("Thing");
        return proposals.insert(
                UUID.randomUUID(),
                projectId,
                proposer,
                UUID.randomUUID(),
                "propose_create_entities",
                arguments,
                "summary",
                "",
                0,
                Duration.ofHours(24));
    }
}
