package wprebuild.app.tag;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import wprebuild.kernel.id.ProjectId;

/** JDBC storage for {@code entity_tag}. Diff updates do not wipe tags absent from {@code from}. */
@Repository
public class JdbcEntityTagRepository implements EntityTagRepository {

    private static final Set<String> ENTITY_TYPES =
            Set.of("Class", "ObjectProperty", "DataProperty", "AnnotationProperty", "NamedIndividual", "Datatype");

    private static final String SELECT_COLUMNS = """
            select project_id, entity_iri, entity_type, tag_id, created_at
            from entity_tag
            """;

    private final JdbcClient jdbc;

    public JdbcEntityTagRepository(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public List<EntityTag> listByEntity(ProjectId projectId, String entityIri, String entityType) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        return List.copyOf(jdbc.sql(SELECT_COLUMNS + """
                        where project_id = ? and entity_iri = ? and entity_type = ?
                        order by tag_id
                        """)
                .param(projectId.value())
                .param(entityIri)
                .param(entityType)
                .query(this::mapTag)
                .list());
    }

    @Override
    public List<EntityTag> listByIris(ProjectId projectId, Collection<String> iris) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(iris, "iris");
        if (iris.isEmpty()) {
            return List.of();
        }
        List<String> distinct = List.copyOf(new LinkedHashSet<>(iris));
        String placeholders = String.join(",", Collections.nCopies(distinct.size(), "?"));
        var spec = jdbc.sql(SELECT_COLUMNS
                        + " where project_id = ? and entity_iri in ("
                        + placeholders
                        + ")\norder by entity_iri, entity_type, tag_id")
                .param(projectId.value());
        for (String iri : distinct) {
            spec = spec.param(iri);
        }
        return List.copyOf(spec.query(this::mapTag).list());
    }

    @Override
    public List<EntityTag> listByTagId(ProjectId projectId, UUID tagId) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(tagId, "tag id");
        return List.copyOf(jdbc.sql(SELECT_COLUMNS + """
                        where project_id = ? and tag_id = ?
                        order by entity_iri, entity_type
                        """)
                .param(projectId.value())
                .param(tagId)
                .query(this::mapTag)
                .list());
    }

    @Override
    @Transactional
    public List<EntityTag> applyDiff(
            ProjectId projectId, String entityIri, String entityType, Set<UUID> fromTagIds, Set<UUID> toTagIds) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(fromTagIds, "from tag ids");
        Objects.requireNonNull(toTagIds, "to tag ids");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (!ENTITY_TYPES.contains(entityType)) {
            throw new IllegalArgumentException("unsupported entity type: " + entityType);
        }
        Set<UUID> existing = new HashSet<>();
        for (EntityTag row : listByEntity(projectId, entityIri, entityType)) {
            existing.add(row.tagId());
        }
        Set<UUID> next = new HashSet<>(existing);
        for (UUID tagId : fromTagIds) {
            Objects.requireNonNull(tagId, "from tag id");
            if (!toTagIds.contains(tagId)) {
                next.remove(tagId);
            }
        }
        for (UUID tagId : toTagIds) {
            Objects.requireNonNull(tagId, "to tag id");
            if (!fromTagIds.contains(tagId)) {
                next.add(tagId);
            }
        }
        for (UUID tagId : existing) {
            if (!next.contains(tagId)) {
                jdbc.sql("""
                                delete from entity_tag
                                where project_id = ? and entity_iri = ? and entity_type = ? and tag_id = ?
                                """)
                        .param(projectId.value())
                        .param(entityIri)
                        .param(entityType)
                        .param(tagId)
                        .update();
            }
        }
        for (UUID tagId : next) {
            if (!existing.contains(tagId)) {
                requireProjectTag(projectId, tagId);
                jdbc.sql("""
                                insert into entity_tag (project_id, entity_iri, entity_type, tag_id)
                                values (?, ?, ?, ?)
                                """)
                        .param(projectId.value())
                        .param(entityIri)
                        .param(entityType)
                        .param(tagId)
                        .update();
            }
        }
        return listByEntity(projectId, entityIri, entityType);
    }

    @Override
    public int removeByTagId(ProjectId projectId, UUID tagId) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(tagId, "tag id");
        return jdbc.sql("delete from entity_tag where project_id = ? and tag_id = ?")
                .param(projectId.value())
                .param(tagId)
                .update();
    }

    private void requireProjectTag(ProjectId projectId, UUID tagId) {
        boolean present = jdbc.sql("select 1 from project_tag where project_id = ? and tag_id = ?")
                .param(projectId.value())
                .param(tagId)
                .query(Integer.class)
                .optional()
                .isPresent();
        if (!present) {
            throw new IllegalArgumentException("unknown tag id for project: " + tagId);
        }
    }

    private EntityTag mapTag(ResultSet rs, int row) throws SQLException {
        return new EntityTag(
                new ProjectId(rs.getObject("project_id", UUID.class)),
                rs.getString("entity_iri"),
                rs.getString("entity_type"),
                rs.getObject("tag_id", UUID.class),
                instant(rs, "created_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value.toInstant();
    }
}
