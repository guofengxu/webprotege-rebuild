package wprebuild.app.proposal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import wprebuild.app.access.JdbcRoleAssignmentRepository;
import wprebuild.app.access.ProjectRole;
import wprebuild.app.bus.CommandBus;
import wprebuild.app.shared.ConflictException;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

@DatabaseTest
class ProposalLimitsTest {

    private static final String TOOL = "propose_create_entities";

    private final CommandBus bus;
    private final ChangeProposalRepository proposals;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final JdbcRoleAssignmentRepository roles;

    private ProjectId projectId;
    private final UserId alice = new UserId("alice-" + UUID.randomUUID());
    private final UserId bob = new UserId("bob-" + UUID.randomUUID());

    ProposalLimitsTest(
            CommandBus bus,
            ChangeProposalRepository proposals,
            JdbcClient jdbc,
            JsonMapper json,
            JdbcRoleAssignmentRepository roles) {
        this.bus = bus;
        this.proposals = proposals;
        this.jdbc = jdbc;
        this.json = json;
        this.roles = roles;
    }

    @BeforeEach
    void seed() {
        projectId = ProjectId.random();
        insertUser(alice);
        insertUser(bob);
        insertProject(projectId, alice);
        roles.assign(projectId, alice, ProjectRole.CAN_VIEW);
        roles.assign(projectId, bob, ProjectRole.CAN_VIEW);
    }

    @Test
    void thirty_first_proposal_in_a_minute_is_rate_limited_and_not_stored() {
        for (int i = 0; i < 30; i++) {
            insertPending(alice, projectId);
        }
        long before = countProposals();
        assertThatThrownBy(() -> create(alice, projectId, smallArgs()))
                .isInstanceOf(ProposalRateLimitedException.class)
                .extracting(failure -> ((ProposalRateLimitedException) failure).code())
                .isEqualTo("PROPOSAL_RATE_LIMITED");
        assertThat(countProposals()).isEqualTo(before);
        create(bob, projectId, smallArgs());
        assertThat(countProposals()).isEqualTo(before + 1);
    }

    @Test
    void fifty_first_pending_proposal_conflicts_until_one_expires() {
        UUID first = null;
        for (int i = 0; i < 50; i++) {
            ChangeProposal stored = insertPending(alice, projectId);
            if (first == null) {
                first = stored.proposalId();
            }
        }
        jdbc.sql("update change_proposal set created_at = now() - interval '2 minutes' where proposer_id = ?")
                .param(alice.value())
                .update();
        long before = countProposals();
        assertThatThrownBy(() -> create(alice, projectId, smallArgs()))
                .isInstanceOf(ConflictException.class)
                .extracting(failure -> ((ConflictException) failure).code())
                .isEqualTo("PROPOSAL_PENDING_LIMIT");
        assertThat(countProposals()).isEqualTo(before);
        jdbc.sql("update change_proposal set expires_at = now() - interval '1 second' where proposal_id = ?")
                .param(first)
                .update();
        create(alice, projectId, smallArgs());
        assertThat(countProposals()).isEqualTo(before + 1);
    }

    @Test
    void arguments_of_65537_bytes_are_rejected_and_not_stored() {
        long before = countProposals();
        JsonNode oversized = oversizedArgs(65537);
        assertThatThrownBy(() -> create(alice, projectId, oversized)).isInstanceOf(IllegalArgumentException.class);
        assertThat(countProposals()).isEqualTo(before);
    }

    private ChangeProposal create(UserId user, ProjectId project, JsonNode arguments) {
        return bus.execute(
                user, new CreateChangeProposal(project, TOOL, arguments, "summary", "", 0, UUID.randomUUID()));
    }

    private ChangeProposal insertPending(UserId proposer, ProjectId project) {
        return proposals.insert(
                UUID.randomUUID(),
                project,
                proposer,
                UUID.randomUUID(),
                TOOL,
                smallArgs(),
                "summary",
                "",
                0,
                Duration.ofHours(24));
    }

    private ObjectNode smallArgs() {
        ObjectNode arguments = json.createObjectNode();
        arguments.put("entityType", "CLASS");
        arguments.putArray("names").add("Box");
        return arguments;
    }

    private JsonNode oversizedArgs(int utf8Bytes) {
        ObjectNode arguments = json.createObjectNode();
        String prefix = "{\"pad\":\"";
        String suffix = "\"}";
        int pad = utf8Bytes - prefix.length() - suffix.length();
        arguments.put("pad", "x".repeat(pad));
        String serialized = json.writeValueAsString(arguments);
        int actual = serialized.getBytes(StandardCharsets.UTF_8).length;
        assertThat(actual).isEqualTo(utf8Bytes);
        return arguments;
    }

    private long countProposals() {
        return jdbc.sql("select count(*) from change_proposal")
                .query(Long.class)
                .single();
    }

    private void insertUser(UserId userId) {
        jdbc.sql("insert into users (user_id, display_name) values (?, ?)")
                .param(userId.value())
                .param(userId.value())
                .update();
    }

    private void insertProject(ProjectId id, UserId owner) {
        jdbc.sql("""
                        insert into projects (
                            project_id, display_name, owner, created_at, created_by, modified_at, modified_by
                        ) values (?, 'Limits', ?, now(), ?, now(), ?)
                        """)
                .param(id.value())
                .param(owner.value())
                .param(owner.value())
                .param(owner.value())
                .update();
    }
}
