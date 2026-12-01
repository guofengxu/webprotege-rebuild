package wprebuild.app.integration;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** JDBC insert and lookup for {@code mail_deliveries}. Claim and write-back land in P6-87. */
@Repository
public class MailDeliveryRepository {

    private final JdbcClient jdbc;

    public MailDeliveryRepository(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    /**
     * Inserts one row. Idempotent on {@code idempotency_key} via {@code on conflict do nothing}
     * (must not catch {@code DuplicateKeyException}: PostgreSQL aborts the outer transaction).
     *
     * @return {@code true} when a new row was inserted
     */
    public boolean insert(String idempotencyKey, String toAddress, String subject, String bodyHtml, String status) {
        Objects.requireNonNull(idempotencyKey, "idempotency key");
        Objects.requireNonNull(toAddress, "to address");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(bodyHtml, "body html");
        Objects.requireNonNull(status, "status");
        int rows = jdbc.sql("""
                        insert into mail_deliveries (
                            idempotency_key, to_address, subject, body_html, status, finished_at
                        ) values (?, ?, ?, ?, ?, case when ? then now() else null end)
                        on conflict (idempotency_key) do nothing
                        """)
                .param(idempotencyKey)
                .param(toAddress)
                .param(subject)
                .param(bodyHtml)
                .param(status)
                .param("SKIPPED".equals(status))
                .update();
        return rows > 0;
    }

    public Optional<MailDelivery> findByIdempotencyKey(String idempotencyKey) {
        Objects.requireNonNull(idempotencyKey, "idempotency key");
        return jdbc.sql("""
                        select delivery_id, idempotency_key, to_address, subject, body_html, status,
                               attempts, next_attempt_at, claim_token, last_error, created_at, finished_at
                        from mail_deliveries
                        where idempotency_key = ?
                        """).param(idempotencyKey).query(this::map).optional();
    }

    private MailDelivery map(ResultSet rs, int row) throws SQLException {
        return new MailDelivery(
                rs.getLong("delivery_id"),
                rs.getString("idempotency_key"),
                rs.getString("to_address"),
                rs.getString("subject"),
                rs.getString("body_html"),
                rs.getString("status"),
                rs.getInt("attempts"),
                instant(rs, "next_attempt_at"),
                rs.getObject("claim_token", UUID.class),
                rs.getString("last_error"),
                instant(rs, "created_at"),
                instantOrNull(rs, "finished_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        if (value == null) {
            throw new IllegalStateException(column + " is null");
        }
        return value.toInstant();
    }

    private static Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
