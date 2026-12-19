package wprebuild.app.proposal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/** JDBC storage for {@code change_proposal}. */
@Repository
public class JdbcChangeProposalRepository implements ChangeProposalRepository {

    private static final String SELECT_COLUMNS = """
            select proposal_id, project_id, proposer_id, api_key_id, tool, arguments::text as arguments,
                   summary, description, base_revision, status, created_at, expires_at, claimed_at,
                   decided_by, decided_at, rev_no, failure_code
            from change_proposal
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcChangeProposalRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    public ChangeProposal insert(
            UUID proposalId,
            ProjectId projectId,
            UserId proposerId,
            UUID apiKeyId,
            String tool,
            JsonNode arguments,
            String summary,
            String description,
            long baseRevision,
            Duration ttl) {
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposerId, "proposer id");
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(arguments, "arguments");
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(ttl, "ttl");
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        jdbc.sql("""
                        insert into change_proposal (
                            proposal_id, project_id, proposer_id, api_key_id, tool, arguments, summary, description,
                            base_revision, status, expires_at
                        ) values (
                            ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?, 'PENDING',
                            now() + (? * interval '1 millisecond')
                        )
                        """)
                .param(proposalId)
                .param(projectId.value())
                .param(proposerId.value())
                .param(apiKeyId)
                .param(tool)
                .param(write(arguments))
                .param(summary)
                .param(description)
                .param(baseRevision)
                .param(ttl.toMillis())
                .update();
        return find(projectId, proposalId).orElseThrow(() -> new IllegalStateException("proposal was not stored"));
    }

    @Override
    public Optional<ChangeProposal> find(ProjectId projectId, UUID proposalId) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        return jdbc.sql(SELECT_COLUMNS + " where project_id = ? and proposal_id = ?")
                .param(projectId.value())
                .param(proposalId)
                .query(this::mapRow)
                .optional();
    }

    @Override
    public boolean claim(ProjectId projectId, UUID proposalId) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        return jdbc.sql("""
                        update change_proposal
                        set status = 'EXECUTING', claimed_at = now()
                        where project_id = ? and proposal_id = ?
                          and status = 'PENDING' and expires_at > now()
                        """).param(projectId.value()).param(proposalId).update() == 1;
    }

    @Override
    public boolean expired(ProjectId projectId, UUID proposalId) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        return jdbc.sql("""
                        select expires_at <= now()
                        from change_proposal
                        where project_id = ? and proposal_id = ?
                        """)
                .param(projectId.value())
                .param(proposalId)
                .query(Boolean.class)
                .optional()
                .orElse(false);
    }

    @Override
    public boolean release(ProjectId projectId, UUID proposalId) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        return jdbc.sql("""
                        update change_proposal
                        set status = 'PENDING', claimed_at = null
                        where project_id = ? and proposal_id = ? and status = 'EXECUTING'
                        """).param(projectId.value()).param(proposalId).update() == 1;
    }

    @Override
    public boolean markApplied(ProjectId projectId, UUID proposalId, long rev, UserId decidedBy) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(decidedBy, "decided by");
        return jdbc.sql("""
                        update change_proposal
                        set status = 'APPLIED', rev_no = ?, failure_code = null,
                            decided_by = ?, decided_at = now()
                        where project_id = ? and proposal_id = ? and status = 'EXECUTING'
                        """)
                        .param(rev)
                        .param(decidedBy.value())
                        .param(projectId.value())
                        .param(proposalId)
                        .update()
                == 1;
    }

    @Override
    public boolean markFailed(ProjectId projectId, UUID proposalId, String code, UserId decidedBy) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(code, "failure code");
        Objects.requireNonNull(decidedBy, "decided by");
        if (code.isBlank()) {
            throw new IllegalArgumentException("failure code must not be blank");
        }
        return jdbc.sql("""
                        update change_proposal
                        set status = 'FAILED', failure_code = ?, rev_no = null,
                            decided_by = ?, decided_at = now()
                        where project_id = ? and proposal_id = ? and status = 'EXECUTING'
                        """)
                        .param(code)
                        .param(decidedBy.value())
                        .param(projectId.value())
                        .param(proposalId)
                        .update()
                == 1;
    }

    @Override
    public boolean rejectIfPending(ProjectId projectId, UUID proposalId, String failureCode, UserId decidedBy) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(failureCode, "failure code");
        Objects.requireNonNull(decidedBy, "decided by");
        if (failureCode.isBlank()) {
            throw new IllegalArgumentException("failure code must not be blank");
        }
        return jdbc.sql("""
                        update change_proposal
                        set status = 'REJECTED', failure_code = ?, rev_no = null,
                            decided_by = ?, decided_at = now()
                        where project_id = ? and proposal_id = ? and status = 'PENDING'
                        """)
                        .param(failureCode)
                        .param(decidedBy.value())
                        .param(projectId.value())
                        .param(proposalId)
                        .update()
                == 1;
    }

    private ChangeProposal mapRow(ResultSet rs, int row) throws SQLException {
        String decidedBy = rs.getString("decided_by");
        Long revNo = rs.getObject("rev_no", Long.class);
        return new ChangeProposal(
                rs.getObject("proposal_id", UUID.class),
                new ProjectId(rs.getObject("project_id", UUID.class)),
                new UserId(rs.getString("proposer_id")),
                rs.getObject("api_key_id", UUID.class),
                rs.getString("tool"),
                read(rs.getString("arguments")),
                rs.getString("summary"),
                rs.getString("description"),
                rs.getLong("base_revision"),
                ProposalStatus.valueOf(rs.getString("status")),
                instant(rs, "created_at"),
                instant(rs, "expires_at"),
                instantOrNull(rs, "claimed_at"),
                decidedBy == null ? null : new UserId(decidedBy),
                instantOrNull(rs, "decided_at"),
                revNo,
                rs.getString("failure_code"));
    }

    private JsonNode read(String raw) {
        return json.readTree(raw).deepCopy();
    }

    private String write(JsonNode node) {
        return json.writeValueAsString(node);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    private static Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
