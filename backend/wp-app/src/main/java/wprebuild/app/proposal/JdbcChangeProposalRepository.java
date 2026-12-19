package wprebuild.app.proposal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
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

    private static final String READOUT_STATE = """
            case
              when status = 'PENDING' and expires_at <= now() then 'EXPIRED'
              when status = 'EXECUTING' and claimed_at <= now() - (? * interval '1 millisecond') then 'UNKNOWN'
              else status
            end
            """;

    private static final String SELECT_COLUMNS = """
            select proposal_id, project_id, proposer_id, api_key_id, tool, arguments::text as arguments,
                   summary, description, base_revision, status, """ + READOUT_STATE + """
             as state, created_at, expires_at, claimed_at,
                   decided_by, decided_at, rev_no, failure_code
            from change_proposal
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ProposalProperties properties;

    public JdbcChangeProposalRepository(JdbcClient jdbc, JsonMapper json, ProposalProperties properties) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.json = Objects.requireNonNull(json, "json");
        this.properties = Objects.requireNonNull(properties, "properties");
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
                .param(timeoutMillis())
                .param(projectId.value())
                .param(proposalId)
                .query(this::mapRow)
                .optional();
    }

    @Override
    public List<ChangeProposal> list(ProjectId projectId, ProposalState state, int page, int size) {
        Objects.requireNonNull(projectId, "project id");
        String stateName = state == null ? null : state.name();
        return jdbc.sql("""
                        select * from (""" + SELECT_COLUMNS + """
                        where project_id = ?) listed
                        where ?::text is null or listed.state = ?
                        order by created_at desc, proposal_id desc
                        limit ? offset ?
                        """)
                .param(timeoutMillis())
                .param(projectId.value())
                .param(stateName)
                .param(stateName)
                .param(size)
                .param((long) page * size)
                .query(this::mapRow)
                .list();
    }

    @Override
    public long count(ProjectId projectId, ProposalState state) {
        Objects.requireNonNull(projectId, "project id");
        String stateName = state == null ? null : state.name();
        return jdbc.sql("""
                        select count(*) from (""" + SELECT_COLUMNS + """
                        where project_id = ?) listed
                        where ?::text is null or listed.state = ?
                        """)
                .param(timeoutMillis())
                .param(projectId.value())
                .param(stateName)
                .param(stateName)
                .query(Long.class)
                .single();
    }

    @Override
    public boolean reject(ProjectId projectId, UUID proposalId, UserId decidedBy) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(decidedBy, "decided by");
        return jdbc.sql("""
                        update change_proposal
                        set status = 'REJECTED', failure_code = 'REJECTED', rev_no = null,
                            decided_by = ?, decided_at = now()
                        where project_id = ? and proposal_id = ?
                          and status = 'PENDING' and expires_at > now()
                        """)
                        .param(decidedBy.value())
                        .param(projectId.value())
                        .param(proposalId)
                        .update()
                == 1;
    }

    @Override
    public boolean withdraw(ProjectId projectId, UUID proposalId, UserId proposer) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(proposer, "proposer");
        return jdbc.sql("""
                        update change_proposal
                        set status = 'REJECTED', failure_code = 'WITHDRAWN', rev_no = null,
                            decided_by = ?, decided_at = now()
                        where project_id = ? and proposal_id = ?
                          and status = 'PENDING' and proposer_id = ?
                        """)
                        .param(proposer.value())
                        .param(projectId.value())
                        .param(proposalId)
                        .param(proposer.value())
                        .update()
                == 1;
    }

    @Override
    public boolean resolveApplied(ProjectId projectId, UUID proposalId, long rev, UserId decidedBy) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(decidedBy, "decided by");
        return timedOutExecutingUpdate("""
                update change_proposal
                set status = 'APPLIED', rev_no = ?, failure_code = null,
                    decided_by = ?, decided_at = now()
                where project_id = ? and proposal_id = ?
                  and status = 'EXECUTING' and claimed_at <= now() - (? * interval '1 millisecond')
                """, rev, decidedBy, projectId, proposalId);
    }

    @Override
    public boolean resolveAbandoned(ProjectId projectId, UUID proposalId, UserId decidedBy) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(decidedBy, "decided by");
        return jdbc.sql("""
                        update change_proposal
                        set status = 'FAILED', failure_code = 'ABANDONED', rev_no = null,
                            decided_by = ?, decided_at = now()
                        where project_id = ? and proposal_id = ?
                          and status = 'EXECUTING' and claimed_at <= now() - (? * interval '1 millisecond')
                        """)
                        .param(decidedBy.value())
                        .param(projectId.value())
                        .param(proposalId)
                        .param(timeoutMillis())
                        .update()
                == 1;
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
                ProposalState.valueOf(rs.getString("state")),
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

    private boolean timedOutExecutingUpdate(
            String sql, long rev, UserId decidedBy, ProjectId projectId, UUID proposalId) {
        return jdbc.sql(sql)
                        .param(rev)
                        .param(decidedBy.value())
                        .param(projectId.value())
                        .param(proposalId)
                        .param(timeoutMillis())
                        .update()
                == 1;
    }

    @Override
    public long countCreatedSince(UserId proposerId, Duration window) {
        Objects.requireNonNull(proposerId, "proposer id");
        Objects.requireNonNull(window, "window");
        if (window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("window must be positive");
        }
        return jdbc.sql("""
                        select count(*)
                        from change_proposal
                        where proposer_id = ? and created_at > now() - (? * interval '1 millisecond')
                        """)
                .param(proposerId.value())
                .param(window.toMillis())
                .query(Long.class)
                .single();
    }

    @Override
    public long countPendingUnexpired(UserId proposerId, ProjectId projectId) {
        Objects.requireNonNull(proposerId, "proposer id");
        Objects.requireNonNull(projectId, "project id");
        return jdbc.sql("""
                        select count(*)
                        from change_proposal
                        where proposer_id = ? and project_id = ?
                          and status = 'PENDING' and expires_at > now()
                        """)
                .param(proposerId.value())
                .param(projectId.value())
                .query(Long.class)
                .single();
    }

    @Override
    public List<ChangeProposal> listOwnKey(
            ProjectId projectId, UserId proposerId, UUID apiKeyId, ProposalState state, int limit) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposerId, "proposer id");
        Objects.requireNonNull(apiKeyId, "api key id");
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1");
        }
        String stateName = state == null ? null : state.name();
        return jdbc.sql("""
                        select * from (""" + SELECT_COLUMNS + """
                        where project_id = ? and proposer_id = ? and api_key_id = ?) listed
                        where ?::text is null or listed.state = ?
                        order by created_at desc, proposal_id desc
                        limit ?
                        """)
                .param(timeoutMillis())
                .param(projectId.value())
                .param(proposerId.value())
                .param(apiKeyId)
                .param(stateName)
                .param(stateName)
                .param(limit)
                .query(this::mapRow)
                .list();
    }

    @Override
    public Optional<ChangeProposal> findOwnKey(ProjectId projectId, UUID proposalId, UserId proposerId, UUID apiKeyId) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(proposalId, "proposal id");
        Objects.requireNonNull(proposerId, "proposer id");
        Objects.requireNonNull(apiKeyId, "api key id");
        return jdbc.sql(SELECT_COLUMNS
                        + " where project_id = ? and proposal_id = ? and proposer_id = ? and api_key_id = ?")
                .param(timeoutMillis())
                .param(projectId.value())
                .param(proposalId)
                .param(proposerId.value())
                .param(apiKeyId)
                .query(this::mapRow)
                .optional();
    }

    private long timeoutMillis() {
        return properties.executingTimeout().toMillis();
    }
}
