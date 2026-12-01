package wprebuild.app.integration;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** JDBC insert, claim, and write-back for {@code mail_deliveries}. */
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

    /**
     * Claims due {@code PENDING} deliveries for send. {@code for update skip locked} avoids
     * dual-dispatcher races; {@code next_attempt_at} is pushed to {@code leaseUntil}.
     */
    public List<ClaimedMailDelivery> claimDue(int limit, Instant leaseUntil) {
        if (limit < 1) {
            return List.of();
        }
        Objects.requireNonNull(leaseUntil, "lease until");
        return List.copyOf(jdbc.sql("""
                        with candidates as (
                            select delivery_id
                            from mail_deliveries
                            where status = 'PENDING'
                              and next_attempt_at <= now()
                            order by delivery_id
                            limit ?
                            for update skip locked
                        )
                        update mail_deliveries d
                        set claim_token = gen_random_uuid(),
                            next_attempt_at = ?
                        from candidates c
                        where d.delivery_id = c.delivery_id
                        returning d.delivery_id, d.claim_token, d.to_address, d.subject, d.body_html, d.attempts
                        """)
                .param(limit)
                .param(OffsetDateTime.ofInstant(leaseUntil, ZoneOffset.UTC))
                .query((rs, row) -> new ClaimedMailDelivery(
                        rs.getLong("delivery_id"),
                        rs.getObject("claim_token", UUID.class),
                        rs.getString("to_address"),
                        rs.getString("subject"),
                        rs.getString("body_html"),
                        rs.getInt("attempts")))
                .list());
    }

    /** Records success when {@code claim_token} still matches (lease CAS). */
    public boolean completeSuccess(long deliveryId, UUID claimToken) {
        Objects.requireNonNull(claimToken, "claim token");
        return jdbc.sql("""
                        update mail_deliveries
                        set status = 'SUCCEEDED',
                            attempts = attempts + 1,
                            last_error = null,
                            finished_at = now(),
                            claim_token = null
                        where delivery_id = ?
                          and claim_token = ?
                          and status = 'PENDING'
                        """).param(deliveryId).param(claimToken).update() > 0;
    }

    /**
     * Records a failed attempt. When {@code giveUp} is true the row becomes {@code FAILED};
     * otherwise it stays {@code PENDING} with {@code nextAttemptAt}.
     */
    public boolean completeFailure(
            long deliveryId, UUID claimToken, String lastError, boolean giveUp, Instant nextAttemptAt) {
        Objects.requireNonNull(claimToken, "claim token");
        Objects.requireNonNull(nextAttemptAt, "next attempt at");
        String error = lastError == null ? null : truncate(lastError, 500);
        return jdbc.sql("""
                        update mail_deliveries
                        set attempts = attempts + 1,
                            last_error = ?,
                            status = case when ? then 'FAILED' else 'PENDING' end,
                            finished_at = case when ? then now() else null end,
                            next_attempt_at = ?,
                            claim_token = null
                        where delivery_id = ?
                          and claim_token = ?
                          and status = 'PENDING'
                        """)
                        .param(error)
                        .param(giveUp)
                        .param(giveUp)
                        .param(OffsetDateTime.ofInstant(nextAttemptAt, ZoneOffset.UTC))
                        .param(deliveryId)
                        .param(claimToken)
                        .update()
                > 0;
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

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
