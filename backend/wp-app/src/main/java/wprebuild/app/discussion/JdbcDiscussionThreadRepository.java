package wprebuild.app.discussion;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/** JDBC storage for entity discussion threads and comments (BS-19 / P6-74). */
@Repository
public class JdbcDiscussionThreadRepository implements DiscussionThreadRepository {

    private final JdbcClient jdbc;

    public JdbcDiscussionThreadRepository(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public List<DiscussionThread> findThreadsByEntity(ProjectId projectId, String entityIri, String entityType) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        // One join query: order threads by earliest comment activity (not position=0).
        List<JoinedRow> rows = jdbc.sql("""
                        select t.thread_id,
                               t.project_id,
                               t.entity_iri,
                               t.entity_type,
                               t.status,
                               c.comment_id,
                               c.created_by,
                               c.created_at,
                               c.updated_at,
                               c.body,
                               c.rendered_body,
                               c.position,
                               (select min(c2.created_at)
                                  from entity_discussion_comment c2
                                 where c2.thread_id = t.thread_id) as first_at
                        from entity_discussion_thread t
                        left join entity_discussion_comment c on c.thread_id = t.thread_id
                        where t.project_id = ? and t.entity_iri = ? and t.entity_type = ?
                        order by first_at desc nulls last, t.thread_id, c.position nulls last, c.comment_id
                        """)
                .param(projectId.value())
                .param(entityIri)
                .param(entityType)
                .query(this::mapJoinedRow)
                .list();
        return assembleThreads(rows);
    }

    @Override
    public Optional<DiscussionThread> findThread(UUID threadId) {
        Objects.requireNonNull(threadId, "thread id");
        Optional<ThreadRow> header =
                jdbc.sql("""
                        select thread_id, project_id, entity_iri, entity_type, status
                        from entity_discussion_thread
                        where thread_id = ?
                        """).param(threadId).query(this::mapThreadRow).optional();
        if (header.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toThread(header.get(), loadComments(threadId)));
    }

    @Override
    public Optional<DiscussionComment> findComment(UUID commentId) {
        Objects.requireNonNull(commentId, "comment id");
        return jdbc.sql("""
                        select comment_id, thread_id, created_by, created_at, updated_at,
                               body, rendered_body, position
                        from entity_discussion_comment
                        where comment_id = ?
                        """).param(commentId).query(this::mapComment).optional();
    }

    @Override
    public Optional<DiscussionThread> findThreadByCommentId(UUID commentId) {
        Objects.requireNonNull(commentId, "comment id");
        Optional<UUID> threadId =
                jdbc.sql("""
                        select thread_id from entity_discussion_comment where comment_id = ?
                        """).param(commentId).query(UUID.class).optional();
        return threadId.flatMap(this::findThread);
    }

    @Override
    @Transactional
    public void saveThread(DiscussionThread thread) {
        Objects.requireNonNull(thread, "thread");
        jdbc.sql("""
                        insert into entity_discussion_thread (
                            thread_id, project_id, entity_iri, entity_type, status
                        ) values (?, ?, ?, ?, ?)
                        """)
                .param(thread.threadId())
                .param(thread.projectId().value())
                .param(thread.entityIri())
                .param(thread.entityType())
                .param(thread.status().name())
                .update();
        for (DiscussionComment comment : thread.comments()) {
            insertComment(comment, thread.threadId());
        }
    }

    @Override
    public void deleteByProject(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        // Comments cascade via FK on thread delete.
        jdbc.sql("delete from entity_discussion_thread where project_id = ?")
                .param(projectId.value())
                .update();
    }

    @Override
    public void addComment(DiscussionComment comment) {
        Objects.requireNonNull(comment, "comment");
        insertComment(comment, comment.threadId());
    }

    @Override
    public void updateComment(DiscussionComment comment) {
        Objects.requireNonNull(comment, "comment");
        // BS-19: edit keeps createdBy / createdAt / position; only body + rendered + updatedAt change.
        int updated = jdbc.sql("""
                        update entity_discussion_comment
                        set updated_at = ?,
                            body = ?,
                            rendered_body = ?
                        where comment_id = ? and thread_id = ?
                        """)
                .param(comment.updatedAt().map(this::stored).orElse(null))
                .param(comment.body())
                .param(comment.renderedBody())
                .param(comment.commentId())
                .param(comment.threadId())
                .update();
        if (updated == 0) {
            throw new IllegalArgumentException("comment not found: " + comment.commentId());
        }
    }

    @Override
    public boolean deleteComment(UUID threadId, UUID commentId) {
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(commentId, "comment id");
        return jdbc.sql("delete from entity_discussion_comment where thread_id = ? and comment_id = ?")
                        .param(threadId)
                        .param(commentId)
                        .update()
                > 0;
    }

    @Override
    public Optional<DiscussionThread> setStatus(UUID threadId, DiscussionStatus status) {
        Objects.requireNonNull(threadId, "thread id");
        Objects.requireNonNull(status, "status");
        int updated = jdbc.sql("update entity_discussion_thread set status = ? where thread_id = ?")
                .param(status.name())
                .param(threadId)
                .update();
        if (updated == 0) {
            return Optional.empty();
        }
        return findThread(threadId);
    }

    @Override
    public boolean deleteThread(UUID threadId) {
        Objects.requireNonNull(threadId, "thread id");
        return jdbc.sql("delete from entity_discussion_thread where thread_id = ?")
                        .param(threadId)
                        .update()
                > 0;
    }

    @Override
    public int replaceEntity(ProjectId projectId, String fromIri, String fromType, String toIri, String toType) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(fromIri, "from iri");
        Objects.requireNonNull(fromType, "from type");
        Objects.requireNonNull(toIri, "to iri");
        Objects.requireNonNull(toType, "to type");
        if (toIri.isBlank() || toType.isBlank()) {
            throw new IllegalArgumentException("target entity iri and type must not be blank");
        }
        return jdbc.sql("""
                        update entity_discussion_thread
                        set entity_iri = ?, entity_type = ?
                        where project_id = ? and entity_iri = ? and entity_type = ?
                        """)
                .param(toIri)
                .param(toType)
                .param(projectId.value())
                .param(fromIri)
                .param(fromType)
                .update();
    }

    @Override
    public List<CommentedEntitySummary> listCommentedEntities(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        // Include empty threads in thread counts; still require ≥1 comment on the entity to list it.
        return List.copyOf(jdbc.sql("""
                        with entities_with_comments as (
                            select distinct t.entity_iri, t.entity_type
                            from entity_discussion_thread t
                            join entity_discussion_comment c on c.thread_id = t.thread_id
                            where t.project_id = ?
                        ),
                        thread_stats as (
                            select t.entity_iri,
                                   t.entity_type,
                                   count(*)::int as total_thread_count,
                                   count(*) filter (where t.status = 'OPEN')::int as open_thread_count
                            from entity_discussion_thread t
                            join entities_with_comments e
                              on e.entity_iri = t.entity_iri and e.entity_type = t.entity_type
                            where t.project_id = ?
                            group by t.entity_iri, t.entity_type
                        ),
                        comment_activity as (
                            select t.entity_iri,
                                   t.entity_type,
                                   c.comment_id,
                                   c.created_by,
                                   coalesce(c.updated_at, c.created_at) as modified_at
                            from entity_discussion_thread t
                            join entity_discussion_comment c on c.thread_id = t.thread_id
                            where t.project_id = ?
                        ),
                        comment_stats as (
                            select entity_iri,
                                   entity_type,
                                   count(*)::int as total_comment_count,
                                   max(modified_at) as last_modified
                            from comment_activity
                            group by entity_iri, entity_type
                        )
                        select ts.entity_iri,
                               ts.entity_type,
                               ts.total_thread_count,
                               ts.open_thread_count,
                               cs.total_comment_count,
                               cs.last_modified,
                               latest.created_by as last_modified_by
                        from thread_stats ts
                        join comment_stats cs
                          on cs.entity_iri = ts.entity_iri and cs.entity_type = ts.entity_type
                        join lateral (
                            select created_by
                            from comment_activity act
                            where act.entity_iri = ts.entity_iri
                              and act.entity_type = ts.entity_type
                              and act.modified_at = cs.last_modified
                            order by act.comment_id
                            limit 1
                        ) latest on true
                        order by ts.entity_iri, ts.entity_type
                        """)
                .param(projectId.value())
                .param(projectId.value())
                .param(projectId.value())
                .query(this::mapSummary)
                .list());
    }

    private void insertComment(DiscussionComment comment, UUID threadId) {
        jdbc.sql("""
                        insert into entity_discussion_comment (
                            comment_id, thread_id, created_by, created_at, updated_at,
                            body, rendered_body, position
                        ) values (?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .param(comment.commentId())
                .param(threadId)
                .param(comment.createdBy().value())
                .param(stored(comment.createdAt()))
                .param(comment.updatedAt().map(this::stored).orElse(null))
                .param(comment.body())
                .param(comment.renderedBody())
                .param(comment.position())
                .update();
    }

    private List<DiscussionComment> loadComments(UUID threadId) {
        return List.copyOf(jdbc.sql("""
                        select comment_id, thread_id, created_by, created_at, updated_at,
                               body, rendered_body, position
                        from entity_discussion_comment
                        where thread_id = ?
                        order by position, comment_id
                        """).param(threadId).query(this::mapComment).list());
    }

    private List<DiscussionThread> assembleThreads(List<JoinedRow> rows) {
        Map<UUID, MutableThread> byId = new LinkedHashMap<>();
        for (JoinedRow row : rows) {
            MutableThread thread = byId.computeIfAbsent(
                    row.threadId(),
                    id -> new MutableThread(id, row.projectId(), row.entityIri(), row.entityType(), row.status()));
            if (row.commentId() != null) {
                thread.comments.add(new DiscussionComment(
                        row.commentId(),
                        row.threadId(),
                        row.createdBy(),
                        row.createdAt(),
                        Optional.ofNullable(row.updatedAt()),
                        row.body(),
                        row.renderedBody(),
                        row.position()));
            }
        }
        List<DiscussionThread> threads = new ArrayList<>(byId.size());
        for (MutableThread thread : byId.values()) {
            threads.add(new DiscussionThread(
                    thread.threadId,
                    thread.projectId,
                    thread.entityIri,
                    thread.entityType,
                    thread.status,
                    thread.comments));
        }
        return List.copyOf(threads);
    }

    private DiscussionThread toThread(ThreadRow header, List<DiscussionComment> comments) {
        return new DiscussionThread(
                header.threadId(),
                header.projectId(),
                header.entityIri(),
                header.entityType(),
                header.status(),
                comments);
    }

    private ThreadRow mapThreadRow(ResultSet rs, int row) throws SQLException {
        return new ThreadRow(
                rs.getObject("thread_id", UUID.class),
                new ProjectId(rs.getObject("project_id", UUID.class)),
                rs.getString("entity_iri"),
                rs.getString("entity_type"),
                DiscussionStatus.valueOf(rs.getString("status")));
    }

    private JoinedRow mapJoinedRow(ResultSet rs, int row) throws SQLException {
        UUID commentId = rs.getObject("comment_id", UUID.class);
        return new JoinedRow(
                rs.getObject("thread_id", UUID.class),
                new ProjectId(rs.getObject("project_id", UUID.class)),
                rs.getString("entity_iri"),
                rs.getString("entity_type"),
                DiscussionStatus.valueOf(rs.getString("status")),
                commentId,
                commentId == null ? null : new UserId(rs.getString("created_by")),
                commentId == null ? null : instant(rs, "created_at"),
                commentId == null ? null : instant(rs, "updated_at"),
                commentId == null ? null : rs.getString("body"),
                commentId == null ? null : rs.getString("rendered_body"),
                commentId == null ? 0 : rs.getInt("position"));
    }

    private DiscussionComment mapComment(ResultSet rs, int row) throws SQLException {
        Instant updated = instant(rs, "updated_at");
        return new DiscussionComment(
                rs.getObject("comment_id", UUID.class),
                rs.getObject("thread_id", UUID.class),
                new UserId(rs.getString("created_by")),
                instant(rs, "created_at"),
                Optional.ofNullable(updated),
                rs.getString("body"),
                rs.getString("rendered_body"),
                rs.getInt("position"));
    }

    private CommentedEntitySummary mapSummary(ResultSet rs, int row) throws SQLException {
        return new CommentedEntitySummary(
                rs.getString("entity_iri"),
                rs.getString("entity_type"),
                rs.getInt("total_thread_count"),
                rs.getInt("open_thread_count"),
                rs.getInt("total_comment_count"),
                instant(rs, "last_modified"),
                new UserId(rs.getString("last_modified_by")));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private OffsetDateTime stored(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private record ThreadRow(
            UUID threadId, ProjectId projectId, String entityIri, String entityType, DiscussionStatus status) {}

    private record JoinedRow(
            UUID threadId,
            ProjectId projectId,
            String entityIri,
            String entityType,
            DiscussionStatus status,
            UUID commentId,
            UserId createdBy,
            Instant createdAt,
            Instant updatedAt,
            String body,
            String renderedBody,
            int position) {}

    private static final class MutableThread {
        private final UUID threadId;
        private final ProjectId projectId;
        private final String entityIri;
        private final String entityType;
        private final DiscussionStatus status;
        private final List<DiscussionComment> comments = new ArrayList<>();

        private MutableThread(
                UUID threadId, ProjectId projectId, String entityIri, String entityType, DiscussionStatus status) {
            this.threadId = threadId;
            this.projectId = projectId;
            this.entityIri = entityIri;
            this.entityType = entityType;
            this.status = status;
        }
    }
}
