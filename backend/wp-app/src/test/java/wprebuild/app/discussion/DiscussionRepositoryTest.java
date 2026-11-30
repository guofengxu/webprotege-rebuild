package wprebuild.app.discussion;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

@DatabaseTest
@Transactional
class DiscussionRepositoryTest {

    private final DiscussionThreadRepository repository;
    private final JdbcClient jdbc;

    private ProjectId projectId;

    DiscussionRepositoryTest(DiscussionThreadRepository repository, JdbcClient jdbc) {
        this.repository = repository;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void seedProject() {
        String userId = "discussion-" + UUID.randomUUID();
        projectId = new ProjectId(UUID.randomUUID());
        jdbc.sql("insert into users (user_id, display_name) values (?, ?)")
                .param(userId)
                .param("Discussion Tester")
                .update();
        jdbc.sql("""
                        insert into projects (
                            project_id, display_name, owner, created_at, created_by, modified_at, modified_by
                        ) values (?, 'Discussions', ?, now(), ?, now(), ?)
                        """)
                .param(projectId.value())
                .param(userId)
                .param(userId)
                .param(userId)
                .update();
    }

    @Test
    void tables_exist_after_migration() {
        List<String> tables = jdbc.sql("""
                        select table_name
                        from information_schema.tables
                        where table_schema = 'public'
                          and table_type = 'BASE TABLE'
                          and table_name in ('entity_discussion_thread', 'entity_discussion_comment')
                        """).query(String.class).list();
        assertThat(tables).containsExactlyInAnyOrder("entity_discussion_thread", "entity_discussion_comment");
    }

    @Test
    void saves_and_loads_thread_with_comments_ordered_by_position() {
        UUID threadId = UUID.randomUUID();
        Instant t0 = Instant.parse("2024-01-01T10:00:00Z");
        Instant t1 = Instant.parse("2024-01-01T11:00:00Z");
        DiscussionComment first = comment(UUID.randomUUID(), threadId, "alice", t0, null, "Hello", "<p>Hello</p>", 0);
        DiscussionComment second = comment(UUID.randomUUID(), threadId, "bob", t1, null, "Reply", "<p>Reply</p>", 1);

        repository.saveThread(new DiscussionThread(
                threadId, projectId, "http://ex.org/A", "CLASS", DiscussionStatus.OPEN, List.of(first, second)));

        List<DiscussionThread> byEntity = repository.findThreadsByEntity(projectId, "http://ex.org/A", "CLASS");
        assertThat(byEntity).hasSize(1);
        DiscussionThread loaded = byEntity.getFirst();
        assertThat(loaded.threadId()).isEqualTo(threadId);
        assertThat(loaded.status()).isEqualTo(DiscussionStatus.OPEN);
        assertThat(loaded.comments()).extracting(DiscussionComment::body).containsExactly("Hello", "Reply");
        assertThat(loaded.comments()).extracting(DiscussionComment::position).containsExactly(0, 1);

        assertThat(repository.findThread(threadId)).contains(loaded);
        assertThat(repository.findComment(first.commentId())).contains(first);
        assertThat(repository.findThreadByCommentId(second.commentId())).contains(loaded);
    }

    @Test
    void appends_updates_and_deletes_comments_and_sets_status() {
        UUID threadId = UUID.randomUUID();
        UUID firstId = UUID.randomUUID();
        Instant t0 = Instant.parse("2024-02-01T09:00:00Z");
        repository.saveThread(new DiscussionThread(
                threadId,
                projectId,
                "http://ex.org/B",
                "CLASS",
                DiscussionStatus.OPEN,
                List.of(comment(firstId, threadId, "alice", t0, null, "Start", "<p>Start</p>", 0))));

        UUID replyId = UUID.randomUUID();
        Instant t1 = Instant.parse("2024-02-01T10:00:00Z");
        DiscussionComment reply = comment(replyId, threadId, "bob", t1, null, "More", "<p>More</p>", 1);
        repository.addComment(reply);

        Instant updatedAt = Instant.parse("2024-02-01T11:00:00Z");
        DiscussionComment edited =
                comment(replyId, threadId, "bob", t1, updatedAt, "More edited", "<p>More edited</p>", 1);
        repository.updateComment(edited);

        DiscussionThread afterEdit = repository.findThread(threadId).orElseThrow();
        assertThat(afterEdit.comments()).hasSize(2);
        assertThat(afterEdit.comments().get(1).body()).isEqualTo("More edited");
        assertThat(afterEdit.comments().get(1).updatedAt()).contains(updatedAt);

        assertThat(repository.deleteComment(threadId, replyId)).isTrue();
        assertThat(repository.findComment(replyId)).isEmpty();
        assertThat(repository.findThread(threadId).orElseThrow().comments()).hasSize(1);

        Optional<DiscussionThread> closed = repository.setStatus(threadId, DiscussionStatus.CLOSED);
        assertThat(closed).isPresent();
        assertThat(closed.get().status()).isEqualTo(DiscussionStatus.CLOSED);
    }

    @Test
    void deleting_thread_cascades_comments() {
        UUID threadId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        Instant t0 = Instant.parse("2024-03-01T08:00:00Z");
        repository.saveThread(new DiscussionThread(
                threadId,
                projectId,
                "http://ex.org/C",
                "NAMED_INDIVIDUAL",
                DiscussionStatus.OPEN,
                List.of(comment(commentId, threadId, "alice", t0, null, "Bye", "<p>Bye</p>", 0))));

        assertThat(repository.deleteThread(threadId)).isTrue();
        assertThat(repository.findThread(threadId)).isEmpty();
        assertThat(repository.findComment(commentId)).isEmpty();

        Long remaining = jdbc.sql("select count(*) from entity_discussion_comment where comment_id = ?")
                .param(commentId)
                .query(Long.class)
                .single();
        assertThat(remaining).isZero();
    }

    @Test
    void replace_entity_retargets_threads() {
        UUID threadId = UUID.randomUUID();
        Instant t0 = Instant.parse("2024-04-01T12:00:00Z");
        repository.saveThread(new DiscussionThread(
                threadId,
                projectId,
                "http://ex.org/Source",
                "CLASS",
                DiscussionStatus.OPEN,
                List.of(comment(UUID.randomUUID(), threadId, "alice", t0, null, "Move me", "<p>Move me</p>", 0))));

        int updated =
                repository.replaceEntity(projectId, "http://ex.org/Source", "CLASS", "http://ex.org/Target", "CLASS");
        assertThat(updated).isEqualTo(1);

        assertThat(repository.findThreadsByEntity(projectId, "http://ex.org/Source", "CLASS"))
                .isEmpty();
        DiscussionThread moved = repository
                .findThreadsByEntity(projectId, "http://ex.org/Target", "CLASS")
                .getFirst();
        assertThat(moved.threadId()).isEqualTo(threadId);
        assertThat(moved.entityIri()).isEqualTo("http://ex.org/Target");
        assertThat(moved.entityType()).isEqualTo("CLASS");
    }

    @Test
    void lists_commented_entity_aggregates() {
        Instant early = Instant.parse("2024-05-01T08:00:00Z");
        Instant mid = Instant.parse("2024-05-01T09:00:00Z");
        Instant late = Instant.parse("2024-05-01T10:00:00Z");

        UUID openThread = UUID.randomUUID();
        repository.saveThread(new DiscussionThread(
                openThread,
                projectId,
                "http://ex.org/Agg",
                "CLASS",
                DiscussionStatus.OPEN,
                List.of(
                        comment(UUID.randomUUID(), openThread, "alice", early, null, "a", "<p>a</p>", 0),
                        comment(UUID.randomUUID(), openThread, "bob", mid, null, "b", "<p>b</p>", 1))));

        UUID closedThread = UUID.randomUUID();
        repository.saveThread(new DiscussionThread(
                closedThread,
                projectId,
                "http://ex.org/Agg",
                "CLASS",
                DiscussionStatus.CLOSED,
                List.of(comment(UUID.randomUUID(), closedThread, "carol", late, late, "c", "<p>c</p>", 0))));

        UUID other = UUID.randomUUID();
        repository.saveThread(new DiscussionThread(
                other,
                projectId,
                "http://ex.org/Other",
                "OBJECT_PROPERTY",
                DiscussionStatus.OPEN,
                List.of(comment(UUID.randomUUID(), other, "dave", early, null, "d", "<p>d</p>", 0))));

        List<CommentedEntitySummary> summaries = repository.listCommentedEntities(projectId);
        assertThat(summaries).hasSize(2);

        CommentedEntitySummary agg = summaries.stream()
                .filter(s -> s.entityIri().equals("http://ex.org/Agg"))
                .findFirst()
                .orElseThrow();
        assertThat(agg.entityType()).isEqualTo("CLASS");
        assertThat(agg.totalThreadCount()).isEqualTo(2);
        assertThat(agg.openThreadCount()).isEqualTo(1);
        assertThat(agg.totalCommentCount()).isEqualTo(3);
        assertThat(agg.lastModified()).isEqualTo(late);
        assertThat(agg.lastModifiedBy()).isEqualTo(new UserId("carol"));
    }

    private static DiscussionComment comment(
            UUID commentId,
            UUID threadId,
            String createdBy,
            Instant createdAt,
            Instant updatedAt,
            String body,
            String renderedBody,
            int position) {
        return new DiscussionComment(
                commentId,
                threadId,
                new UserId(createdBy),
                createdAt,
                Optional.ofNullable(updatedAt),
                body,
                renderedBody,
                position);
    }
}
