package wprebuild.app.tag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;

@DatabaseTest
@Transactional
class ProjectTagRepositoryTest {

    private final ProjectTagRepository tags;
    private final EntityTagRepository entityTags;
    private final JdbcClient jdbc;

    private ProjectId projectId;

    ProjectTagRepositoryTest(ProjectTagRepository tags, EntityTagRepository entityTags, JdbcClient jdbc) {
        this.tags = tags;
        this.entityTags = entityTags;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void seedProject() {
        String userId = "tag-" + UUID.randomUUID();
        projectId = ProjectId.random();
        jdbc.sql("insert into users (user_id, display_name) values (?, ?)")
                .param(userId)
                .param("Tag Tester")
                .update();
        jdbc.sql("""
                        insert into projects (
                            project_id, display_name, owner, created_at, created_by, modified_at, modified_by
                        ) values (?, 'Tags', ?, now(), ?, now(), ?)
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
                          and table_name in ('project_tag', 'entity_tag')
                        """).query(String.class).list();
        assertThat(tables).containsExactlyInAnyOrder("project_tag", "entity_tag");
    }

    @Test
    void lists_tags_by_project_and_round_trips_criteria() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        tags.save(
                projectId,
                write(first, "Needs review", "Check axioms", "#fff", "#c00", "[{\"type\":\"EntityTypeIsOneOf\"}]"));
        tags.save(projectId, write(second, "Deprecated", "", "#000", "#eee", "[]"));

        List<ProjectTag> listed = tags.listByProject(projectId);
        assertThat(listed).extracting(ProjectTag::tagId).containsExactly(second, first);
        assertThat(listed).extracting(ProjectTag::label).containsExactly("Deprecated", "Needs review");
        ProjectTag loaded = tags.findById(projectId, first).orElseThrow();
        assertThat(loaded.description()).isEqualTo("Check axioms");
        assertThat(loaded.color()).isEqualTo("#fff");
        assertThat(loaded.backgroundColor()).isEqualTo("#c00");
        assertThat(loaded.criteriaJson()).contains("EntityTypeIsOneOf");
        assertThat(loaded.createdAt()).isNotNull();
        assertThat(loaded.updatedAt()).isNotNull();
    }

    @Test
    void rejects_duplicate_label_in_same_project() {
        tags.save(projectId, write(UUID.randomUUID(), "Shared", "", null, null, "[]"));
        assertThatThrownBy(() -> tags.save(projectId, write(UUID.randomUUID(), "Shared", "other", null, null, "[]")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void allows_the_same_label_in_another_project() {
        ProjectId other = seedOtherProject();
        tags.save(projectId, write(UUID.randomUUID(), "Shared", "", null, null, "[]"));
        ProjectTag copied = tags.save(other, write(UUID.randomUUID(), "Shared", "", null, null, "[]"));
        assertThat(copied.label()).isEqualTo("Shared");
        assertThat(tags.listByProject(projectId)).hasSize(1);
        assertThat(tags.listByProject(other)).hasSize(1);
    }

    @Test
    void delete_strips_entity_rows_for_that_tag() {
        UUID kept = UUID.randomUUID();
        UUID removed = UUID.randomUUID();
        tags.save(projectId, write(kept, "Keep", "", "#111", "#222", "[]"));
        tags.save(projectId, write(removed, "Drop", "", "#333", "#444", "[]"));
        entityTags.applyDiff(projectId, "http://example.org/ClsA", "Class", Set.of(), Set.of(kept, removed));

        assertThat(tags.delete(projectId, removed)).isTrue();
        assertThat(tags.findById(projectId, removed)).isEmpty();
        assertThat(entityTags.listByTagId(projectId, removed)).isEmpty();
        assertThat(entityTags.listByEntity(projectId, "http://example.org/ClsA", "Class"))
                .extracting(EntityTag::tagId)
                .containsExactly(kept);
        assertThat(tags.delete(projectId, removed)).isFalse();
    }

    @Test
    void replace_all_deletes_removed_tags_and_strips_entity_rows() {
        UUID kept = UUID.randomUUID();
        UUID removed = UUID.randomUUID();
        tags.save(projectId, write(kept, "Keep", "", "#111", "#222", "[]"));
        tags.save(projectId, write(removed, "Drop", "gone", "#333", "#444", "[{\"type\":\"SubClassOf\"}]"));
        entityTags.applyDiff(projectId, "http://example.org/ClsA", "Class", Set.of(), Set.of(kept, removed));
        entityTags.applyDiff(projectId, "http://example.org/ClsB", "Class", Set.of(), Set.of(removed));

        tags.replaceAll(
                projectId,
                List.of(write(kept, "Keep renamed", "updated", "#aaa", "#bbb", "[{\"type\":\"EntityTypeIsOneOf\"}]")));

        assertThat(tags.findById(projectId, removed)).isEmpty();
        assertThat(tags.listByProject(projectId)).extracting(ProjectTag::tagId).containsExactly(kept);
        ProjectTag renamed = tags.findById(projectId, kept).orElseThrow();
        assertThat(renamed.label()).isEqualTo("Keep renamed");
        assertThat(renamed.description()).isEqualTo("updated");
        assertThat(renamed.criteriaJson()).contains("EntityTypeIsOneOf");
        assertThat(entityTags.listByTagId(projectId, removed)).isEmpty();
        assertThat(entityTags.listByEntity(projectId, "http://example.org/ClsA", "Class"))
                .extracting(EntityTag::tagId)
                .containsExactly(kept);
        assertThat(entityTags.listByEntity(projectId, "http://example.org/ClsB", "Class"))
                .isEmpty();
    }

    private ProjectId seedOtherProject() {
        String userId = "tag-other-" + UUID.randomUUID();
        ProjectId other = ProjectId.random();
        jdbc.sql("insert into users (user_id, display_name) values (?, ?)")
                .param(userId)
                .param("Other Tag Tester")
                .update();
        jdbc.sql("""
                        insert into projects (
                            project_id, display_name, owner, created_at, created_by, modified_at, modified_by
                        ) values (?, 'Other Tags', ?, now(), ?, now(), ?)
                        """)
                .param(other.value())
                .param(userId)
                .param(userId)
                .param(userId)
                .update();
        return other;
    }

    private static ProjectTagWrite write(
            UUID tagId, String label, String description, String color, String backgroundColor, String criteriaJson) {
        return new ProjectTagWrite(tagId, label, description, color, backgroundColor, criteriaJson);
    }
}
