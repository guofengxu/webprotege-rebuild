package wprebuild.app.projection;

import java.sql.PreparedStatement;
import java.sql.Types;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import wprebuild.app.projection.ProjectionSnapshot.EnumerationMemberRow;
import wprebuild.app.projection.ProjectionSnapshot.FunctionalPropertyRow;
import wprebuild.app.projection.ProjectionSnapshot.RestrictionRow;
import wprebuild.kernel.id.ProjectId;

/**
 * Inserts and subject-deletes the three V17 constraint tables. Called from {@link ProjectionWriter}
 * inside the same transaction and advisory lock.
 */
final class ProjectionConstraintWriter {

    private static final int BATCH_SIZE = ProjectionWriter.BATCH_SIZE;

    private final JdbcTemplate jdbcTemplate;

    ProjectionConstraintWriter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
    }

    void insert(ProjectId projectId, ProjectionSnapshot snapshot) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(snapshot, "snapshot");
        insertRestrictions(projectId, snapshot.restrictions());
        insertFunctional(projectId, snapshot.functional());
        insertEnumerations(projectId, snapshot.enumerations());
    }

    void deleteSubjectRows(UUID projectId, String[] iris) {
        deleteWhereIriIn(
                "delete from projection.class_restrictions where project_id = ? and class_iri = any (?)",
                projectId,
                iris);
        deleteWhereIriIn(
                "delete from projection.functional_properties where project_id = ? and property_iri = any (?)",
                projectId,
                iris);
        deleteWhereIriIn(
                "delete from projection.enumeration_members where project_id = ? and owner_iri = any (?)",
                projectId,
                iris);
    }

    private void insertRestrictions(ProjectId projectId, List<RestrictionRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate("""
                insert into projection.class_restrictions
                    (project_id, class_iri, property_iri, property_kind, min_count, max_count, filler_iri)
                values (?, ?, ?, ?, ?, ?, ?)
                """, rows, BATCH_SIZE, (statement, row) -> {
            statement.setObject(1, projectId.value());
            statement.setString(2, row.classIri());
            statement.setString(3, row.propertyIri());
            statement.setString(4, row.propertyKind());
            setNullableInt(statement, 5, row.minCount());
            setNullableInt(statement, 6, row.maxCount());
            statement.setString(7, row.fillerIri());
        });
    }

    private void insertFunctional(ProjectId projectId, List<FunctionalPropertyRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate("""
                insert into projection.functional_properties (project_id, property_iri, property_kind)
                values (?, ?, ?)
                """, rows, BATCH_SIZE, (statement, row) -> {
            statement.setObject(1, projectId.value());
            statement.setString(2, row.propertyIri());
            statement.setString(3, row.propertyKind());
        });
    }

    private void insertEnumerations(ProjectId projectId, List<EnumerationMemberRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate("""
                insert into projection.enumeration_members
                    (project_id, owner_iri, owner_kind, enumeration_no, member_kind, member, datatype_iri)
                values (?, ?, ?, ?, ?, ?, ?)
                """, rows, BATCH_SIZE, (statement, row) -> {
            statement.setObject(1, projectId.value());
            statement.setString(2, row.ownerIri());
            statement.setString(3, row.ownerKind());
            statement.setInt(4, row.enumerationNo());
            statement.setString(5, row.memberKind());
            statement.setString(6, row.member());
            statement.setString(7, row.datatypeIri());
        });
    }

    private void deleteWhereIriIn(String sql, UUID projectId, String[] iris) {
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql);
            statement.setObject(1, projectId);
            statement.setArray(2, connection.createArrayOf("text", iris));
            return statement;
        });
    }

    private static void setNullableInt(PreparedStatement statement, int index, Integer value)
            throws java.sql.SQLException {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setInt(index, value);
        }
    }
}
