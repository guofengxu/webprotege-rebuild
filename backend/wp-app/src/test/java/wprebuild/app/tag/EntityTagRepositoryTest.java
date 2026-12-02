package wprebuild.app.tag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;

@DatabaseTest
@Transactional
class EntityTagRepositoryTest {

    private static final String CLASS_IRI = "http://example.org/ClsA";
    private static final String CLASS_TYPE = "Class";

    private final ProjectTagRepository tags;
    private final EntityTagRepository entityTags;
    private final JdbcClient jdbc;

    private ProjectId projectId;
    private UUID tagA;
    private UUID tagB;
    private UUID tagC;

    EntityTagRepositoryTest(ProjectTagRepository tags, EntityTagRepository entityTags, JdbcClient jdbc) {
        this.tags = tags;
        this.entityTags = entityTags;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void seedProjectAndTags() {
        String userId = "etag-" + UUID.randomUUID();
        projectId = ProjectId.random();
        jdbc.sql("insert into users (user_id, display_name) values (?, ?)")
                .param(userId)
                .param("Entity Tag Tester")
                .update();
        jdbc.sql("""
                        insert into projects (
                            project_id, display_name, owner, created_at, created_by, modified_at, modified_by
                        ) values (?, 'Entity Tags', ?, now(), ?, now(), ?)
                        """)
                .param(projectId.value())
                .param(userId)
                .param(userId)
                .param(userId)
                .update();
        tagA = UUID.randomUUID();
        tagB = UUID.randomUUID();
        tagC = UUID.randomUUID();
        tags.save(projectId, new ProjectTagWrite(tagA, "A", "", null, null, "[]"));
        tags.save(projectId, new ProjectTagWrite(tagB, "B", "", null, null, "[]"));
        tags.save(projectId, new ProjectTagWrite(tagC, "C", "", null, null, "[]"));
    }

    @Test
    void table_exists_after_migration() {
        List<String> tables = jdbc.sql("""
                        select table_name
                        from information_schema.tables
                        where table_schema = 'public'
                          and table_type = 'BASE TABLE'
                          and table_name = 'entity_tag'
                        """).query(String.class).list();
        assertThat(tables).containsExactly("entity_tag");
    }

    @Test
    void apply_diff_does_not_clear_tags_absent_from_from() {
        entityTags.applyDiff(projectId, CLASS_IRI, CLASS_TYPE, Set.of(), Set.of(tagA, tagB, tagC));

        List<EntityTag> next =
                entityTags.applyDiff(projectId, CLASS_IRI, CLASS_TYPE, Set.of(tagA, tagB), Set.of(tagB, tagA));
        // from={A,B} to={B,A}: no add/remove; C was not in from so it stays (BS-23).
        assertThat(next).extracting(EntityTag::tagId).containsExactlyInAnyOrder(tagA, tagB, tagC);

        List<EntityTag> afterRemove =
                entityTags.applyDiff(projectId, CLASS_IRI, CLASS_TYPE, Set.of(tagA, tagC), Set.of(tagC));
        assertThat(afterRemove).extracting(EntityTag::tagId).containsExactlyInAnyOrder(tagB, tagC);
        assertThat(entityTags.listByEntity(projectId, CLASS_IRI, CLASS_TYPE))
                .extracting(EntityTag::tagId)
                .containsExactlyInAnyOrder(tagB, tagC);
    }

    @Test
    void apply_diff_adds_only_tags_in_to_minus_from() {
        entityTags.applyDiff(projectId, CLASS_IRI, CLASS_TYPE, Set.of(), Set.of(tagA));
        List<EntityTag> next = entityTags.applyDiff(projectId, CLASS_IRI, CLASS_TYPE, Set.of(tagA), Set.of(tagA, tagB));
        assertThat(next).extracting(EntityTag::tagId).containsExactlyInAnyOrder(tagA, tagB);
    }

    @Test
    void remove_by_tag_id_strips_every_entity_row() {
        entityTags.applyDiff(projectId, CLASS_IRI, CLASS_TYPE, Set.of(), Set.of(tagA, tagB));
        entityTags.applyDiff(projectId, "http://example.org/ClsB", CLASS_TYPE, Set.of(), Set.of(tagA));
        entityTags.applyDiff(projectId, "http://example.org/prop", "ObjectProperty", Set.of(), Set.of(tagA, tagC));

        assertThat(entityTags.removeByTagId(projectId, tagA)).isEqualTo(3);
        assertThat(entityTags.listByTagId(projectId, tagA)).isEmpty();
        assertThat(entityTags.listByEntity(projectId, CLASS_IRI, CLASS_TYPE))
                .extracting(EntityTag::tagId)
                .containsExactly(tagB);
        assertThat(entityTags.listByEntity(projectId, "http://example.org/ClsB", CLASS_TYPE))
                .isEmpty();
        assertThat(entityTags.listByEntity(projectId, "http://example.org/prop", "ObjectProperty"))
                .extracting(EntityTag::tagId)
                .containsExactly(tagC);
        assertThat(entityTags.removeByTagId(projectId, tagA)).isZero();
    }

    @Test
    void apply_diff_rejects_unknown_tag_id() {
        UUID missing = UUID.randomUUID();
        assertThatThrownBy(() -> entityTags.applyDiff(projectId, CLASS_IRI, CLASS_TYPE, Set.of(), Set.of(missing)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tag");
    }
}
