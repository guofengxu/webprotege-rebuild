package wprebuild.app.watch;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/** JDBC storage for {@code entity_watch}. */
@Repository
public class JdbcWatchRepository implements WatchRepository {

    private static final Set<String> ENTITY_TYPES =
            Set.of("Class", "ObjectProperty", "DataProperty", "AnnotationProperty", "NamedIndividual", "Datatype");

    private static final String SELECT_COLUMNS = """
            select project_id, user_id, entity_iri, entity_type, watch_type, created_at, updated_at
            from entity_watch
            """;

    private final JdbcClient jdbc;

    public JdbcWatchRepository(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public List<EntityWatch> listByUser(ProjectId projectId, UserId userId) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(userId, "user id");
        return List.copyOf(jdbc.sql(SELECT_COLUMNS + """
                        where project_id = ? and user_id = ?
                        order by entity_iri, entity_type
                        """)
                .param(projectId.value())
                .param(userId.value())
                .query(this::mapWatch)
                .list());
    }

    @Override
    public List<EntityWatch> findByEntity(ProjectId projectId, String entityIri, String entityType) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        return List.copyOf(jdbc.sql(SELECT_COLUMNS + """
                        where project_id = ? and entity_iri = ? and entity_type = ?
                        order by user_id
                        """)
                .param(projectId.value())
                .param(entityIri)
                .param(entityType)
                .query(this::mapWatch)
                .list());
    }

    @Override
    public Optional<EntityWatch> findByUserAndEntity(
            ProjectId projectId, UserId userId, String entityIri, String entityType) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(userId, "user id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        return jdbc.sql(SELECT_COLUMNS + """
                        where project_id = ? and user_id = ? and entity_iri = ? and entity_type = ?
                        """)
                .param(projectId.value())
                .param(userId.value())
                .param(entityIri)
                .param(entityType)
                .query(this::mapWatch)
                .optional();
    }

    @Override
    public List<EntityWatch> listByProject(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        return List.copyOf(jdbc.sql(SELECT_COLUMNS + """
                        where project_id = ?
                        order by user_id, entity_iri, entity_type
                        """)
                .param(projectId.value())
                .query(this::mapWatch)
                .list());
    }

    @Override
    public EntityWatch upsert(
            ProjectId projectId, UserId userId, String entityIri, String entityType, WatchType watchType) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(userId, "user id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(watchType, "watch type");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (!ENTITY_TYPES.contains(entityType)) {
            throw new IllegalArgumentException("unsupported entity type: " + entityType);
        }
        return jdbc.sql("""
                        insert into entity_watch (
                            project_id, user_id, entity_iri, entity_type, watch_type
                        ) values (?, ?, ?, ?, ?)
                        on conflict (project_id, user_id, entity_iri, entity_type) do update
                        set watch_type = excluded.watch_type,
                            updated_at = now()
                        returning project_id, user_id, entity_iri, entity_type, watch_type, created_at, updated_at
                        """)
                .param(projectId.value())
                .param(userId.value())
                .param(entityIri)
                .param(entityType)
                .param(watchType.name())
                .query(this::mapWatch)
                .single();
    }

    @Override
    public boolean delete(
            ProjectId projectId, UserId userId, String entityIri, String entityType, WatchType watchType) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(userId, "user id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(watchType, "watch type");
        return jdbc.sql("""
                        delete from entity_watch
                        where project_id = ?
                          and user_id = ?
                          and entity_iri = ?
                          and entity_type = ?
                          and watch_type = ?
                        """)
                        .param(projectId.value())
                        .param(userId.value())
                        .param(entityIri)
                        .param(entityType)
                        .param(watchType.name())
                        .update()
                > 0;
    }

    @Override
    public boolean deleteByUserAndEntity(ProjectId projectId, UserId userId, String entityIri, String entityType) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(userId, "user id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        return jdbc.sql("""
                        delete from entity_watch
                        where project_id = ?
                          and user_id = ?
                          and entity_iri = ?
                          and entity_type = ?
                        """)
                        .param(projectId.value())
                        .param(userId.value())
                        .param(entityIri)
                        .param(entityType)
                        .update()
                > 0;
    }

    private EntityWatch mapWatch(ResultSet rs, int row) throws SQLException {
        return new EntityWatch(
                new ProjectId(rs.getObject("project_id", UUID.class)),
                new UserId(rs.getString("user_id")),
                rs.getString("entity_iri"),
                rs.getString("entity_type"),
                WatchType.valueOf(rs.getString("watch_type")),
                instant(rs, "created_at"),
                instant(rs, "updated_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value.toInstant();
    }
}
