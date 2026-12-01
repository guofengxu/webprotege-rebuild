package wprebuild.app.watch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

@DatabaseTest
@Transactional
class WatchRepositoryTest {

    private static final String CLASS_IRI = "http://example.org/ClsA";
    private static final String CLASS_TYPE = "Class";

    private final WatchRepository repository;
    private final JdbcClient jdbc;

    private ProjectId projectId;
    private UserId userId;

    WatchRepositoryTest(WatchRepository repository, JdbcClient jdbc) {
        this.repository = repository;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void seedProject() {
        userId = new UserId("watch-" + UUID.randomUUID());
        projectId = ProjectId.random();
        jdbc.sql("insert into users (user_id, display_name) values (?, ?)")
                .param(userId.value())
                .param("Watch Tester")
                .update();
        jdbc.sql("""
                        insert into projects (
                            project_id, display_name, owner, created_at, created_by, modified_at, modified_by
                        ) values (?, 'Watches', ?, now(), ?, now(), ?)
                        """)
                .param(projectId.value())
                .param(userId.value())
                .param(userId.value())
                .param(userId.value())
                .update();
    }

    @Test
    void table_exists_after_migration() {
        List<String> tables = jdbc.sql("""
                        select table_name
                        from information_schema.tables
                        where table_schema = 'public'
                          and table_type = 'BASE TABLE'
                          and table_name = 'entity_watch'
                        """).query(String.class).list();
        assertThat(tables).containsExactly("entity_watch");
    }

    @Test
    void upsert_branch_overwrites_entity() {
        repository.upsert(projectId, userId, CLASS_IRI, CLASS_TYPE, WatchType.ENTITY);
        EntityWatch replaced = repository.upsert(projectId, userId, CLASS_IRI, CLASS_TYPE, WatchType.BRANCH);

        assertThat(replaced.watchType()).isEqualTo(WatchType.BRANCH);
        assertThat(repository.findByEntity(projectId, CLASS_IRI, CLASS_TYPE))
                .extracting(EntityWatch::watchType)
                .containsExactly(WatchType.BRANCH);
        assertThat(repository.listByUser(projectId, userId)).hasSize(1);
        Long rows = jdbc.sql("select count(*) from entity_watch where project_id = ?")
                .param(projectId.value())
                .query(Long.class)
                .single();
        assertThat(rows).isEqualTo(1L);
    }

    @Test
    void delete_matches_the_exact_key_only() {
        UserId otherUser = new UserId("watch-other-" + UUID.randomUUID());
        jdbc.sql("insert into users (user_id, display_name) values (?, ?)")
                .param(otherUser.value())
                .param("Other Watcher")
                .update();
        repository.upsert(projectId, userId, CLASS_IRI, CLASS_TYPE, WatchType.BRANCH);
        repository.upsert(projectId, otherUser, CLASS_IRI, CLASS_TYPE, WatchType.ENTITY);
        repository.upsert(projectId, userId, "http://example.org/ClsB", CLASS_TYPE, WatchType.ENTITY);

        assertThat(repository.delete(projectId, userId, CLASS_IRI, CLASS_TYPE, WatchType.ENTITY))
                .isFalse();
        assertThat(repository.listByUser(projectId, userId)).hasSize(2);

        assertThat(repository.delete(projectId, userId, CLASS_IRI, CLASS_TYPE, WatchType.BRANCH))
                .isTrue();
        assertThat(repository.findByEntity(projectId, CLASS_IRI, CLASS_TYPE))
                .extracting(EntityWatch::userId)
                .containsExactly(otherUser);
        assertThat(repository.listByUser(projectId, userId))
                .extracting(EntityWatch::entityIri)
                .containsExactly("http://example.org/ClsB");
        assertThat(repository.listByProject(projectId)).hasSize(2);
    }

    @Test
    void find_and_delete_by_user_and_entity_ignore_watch_type() {
        repository.upsert(projectId, userId, CLASS_IRI, CLASS_TYPE, WatchType.BRANCH);
        assertThat(repository.findByUserAndEntity(projectId, userId, CLASS_IRI, CLASS_TYPE))
                .map(EntityWatch::watchType)
                .contains(WatchType.BRANCH);
        assertThat(repository.deleteByUserAndEntity(projectId, userId, CLASS_IRI, CLASS_TYPE))
                .isTrue();
        assertThat(repository.findByUserAndEntity(projectId, userId, CLASS_IRI, CLASS_TYPE))
                .isEmpty();
        assertThat(repository.deleteByUserAndEntity(projectId, userId, CLASS_IRI, CLASS_TYPE))
                .isFalse();
    }

    @Test
    void rejects_missing_user_as_foreign_key() {
        UserId missing = new UserId("missing-" + UUID.randomUUID());
        assertThatThrownBy(() -> repository.upsert(projectId, missing, CLASS_IRI, CLASS_TYPE, WatchType.ENTITY))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
