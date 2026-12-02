package wprebuild.app.tag;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.kernel.id.ProjectId;

/** JDBC storage for {@code project_tag}. Catalogue replace strips dropped tags (BS-23). */
@Repository
public class JdbcProjectTagRepository implements ProjectTagRepository {

    private static final String SELECT_COLUMNS = """
            select tag_id, project_id, label, description, color, background_color,
                   criteria::text as criteria, created_at, updated_at
            from project_tag
            """;

    private final JdbcClient jdbc;
    private final EntityTagRepository entityTags;

    public JdbcProjectTagRepository(JdbcClient jdbc, EntityTagRepository entityTags) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.entityTags = Objects.requireNonNull(entityTags, "entity tags");
    }

    @Override
    public List<ProjectTag> listByProject(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        return List.copyOf(jdbc.sql(SELECT_COLUMNS + """
                        where project_id = ?
                        order by label, tag_id
                        """)
                .param(projectId.value())
                .query(this::mapTag)
                .list());
    }

    @Override
    public Optional<ProjectTag> findById(ProjectId projectId, UUID tagId) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(tagId, "tag id");
        return jdbc.sql(SELECT_COLUMNS + """
                        where project_id = ? and tag_id = ?
                        """)
                .param(projectId.value())
                .param(tagId)
                .query(this::mapTag)
                .optional();
    }

    @Override
    public ProjectTag save(ProjectId projectId, ProjectTagWrite write) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(write, "tag write");
        jdbc.sql("""
                        insert into project_tag (
                            tag_id, project_id, label, description, color, background_color, criteria
                        ) values (?, ?, ?, ?, ?, ?, cast(? as jsonb))
                        on conflict (tag_id) do update
                        set label = excluded.label,
                            description = excluded.description,
                            color = excluded.color,
                            background_color = excluded.background_color,
                            criteria = excluded.criteria,
                            updated_at = now()
                        where project_tag.project_id = excluded.project_id
                        """)
                .param(write.tagId())
                .param(projectId.value())
                .param(write.label())
                .param(nullToEmpty(write.description()))
                .param(write.color())
                .param(write.backgroundColor())
                .param(criteriaJson(write))
                .update();
        return findById(projectId, write.tagId())
                .orElseThrow(
                        () -> new IllegalArgumentException("tag does not belong to this project: " + write.tagId()));
    }

    @Override
    @Transactional
    public void replaceAll(ProjectId projectId, List<ProjectTagWrite> tags) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(tags, "tags");
        Set<UUID> kept = new HashSet<>();
        for (ProjectTagWrite write : tags) {
            Objects.requireNonNull(write, "tag write");
            if (!kept.add(write.tagId())) {
                throw new IllegalArgumentException("duplicate tag id: " + write.tagId());
            }
        }
        List<UUID> current = jdbc.sql("select tag_id from project_tag where project_id = ?")
                .param(projectId.value())
                .query(UUID.class)
                .list();
        for (UUID tagId : current) {
            if (!kept.contains(tagId)) {
                entityTags.removeByTagId(projectId, tagId);
            }
        }
        jdbc.sql("delete from project_tag where project_id = ?")
                .param(projectId.value())
                .update();
        for (ProjectTagWrite write : tags) {
            jdbc.sql("""
                            insert into project_tag (
                                tag_id, project_id, label, description, color, background_color, criteria
                            ) values (?, ?, ?, ?, ?, ?, cast(? as jsonb))
                            """)
                    .param(write.tagId())
                    .param(projectId.value())
                    .param(write.label())
                    .param(nullToEmpty(write.description()))
                    .param(write.color())
                    .param(write.backgroundColor())
                    .param(criteriaJson(write))
                    .update();
        }
    }

    @Override
    @Transactional
    public boolean delete(ProjectId projectId, UUID tagId) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(tagId, "tag id");
        entityTags.removeByTagId(projectId, tagId);
        return jdbc.sql("delete from project_tag where project_id = ? and tag_id = ?")
                        .param(projectId.value())
                        .param(tagId)
                        .update()
                > 0;
    }

    private ProjectTag mapTag(ResultSet rs, int row) throws SQLException {
        String description = rs.getString("description");
        return new ProjectTag(
                rs.getObject("tag_id", UUID.class),
                new ProjectId(rs.getObject("project_id", UUID.class)),
                rs.getString("label"),
                description == null ? "" : description,
                rs.getString("color"),
                rs.getString("background_color"),
                rs.getString("criteria"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value.toInstant();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String criteriaJson(ProjectTagWrite write) {
        String raw = write.criteriaJson();
        return raw == null || raw.isBlank() ? "[]" : raw;
    }
}
