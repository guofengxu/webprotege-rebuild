package wprebuild.instances.app;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** {@code idempotency_keys} in the instance-store database (P6-64). */
@Repository
class JdbcIdempotencyKeyRepository {

    private final JdbcTemplate jdbc;

    JdbcIdempotencyKeyRepository(@Qualifier(InstancesDataSourceConfig.INSTANCES_DATA_SOURCE) DataSource dataSource) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource"));
    }

    Optional<StoredResponse> find(UUID apiKeyId, String idemKey) {
        return jdbc
                .query(
                        """
                        select request_hash, response_status, response_body, created_at
                        from idempotency_keys
                        where api_key_id = ? and idem_key = ?
                        """,
                        (rs, rowNum) -> new StoredResponse(
                                rs.getString("request_hash"),
                                rs.getInt("response_status"),
                                rs.getString("response_body"),
                                rs.getTimestamp("created_at").toInstant()),
                        apiKeyId,
                        idemKey)
                .stream()
                .findFirst();
    }

    /**
     * Claims the key before the batch runs ({@code response_status = 0}). Concurrent claims lose
     * ({@code ON CONFLICT DO NOTHING}) and must {@link #find} the winner.
     *
     * @return {@code 1} if this caller owns the key, {@code 0} if it already existed
     */
    int tryReserve(UUID apiKeyId, String idemKey, String requestHash, Instant createdAt) {
        return jdbc.update("""
                insert into idempotency_keys
                    (api_key_id, idem_key, request_hash, response_status, response_body, created_at)
                values (?, ?, ?, 0, null, ?)
                on conflict (api_key_id, idem_key) do nothing
                """, apiKeyId, idemKey, requestHash, Timestamp.from(createdAt));
    }

    int complete(UUID apiKeyId, String idemKey, int responseStatus, String responseBodyJson) {
        return jdbc.update("""
                update idempotency_keys
                set response_status = ?, response_body = ?::jsonb
                where api_key_id = ? and idem_key = ?
                """, responseStatus, responseBodyJson, apiKeyId, idemKey);
    }

    int delete(UUID apiKeyId, String idemKey) {
        return jdbc.update("delete from idempotency_keys where api_key_id = ? and idem_key = ?", apiKeyId, idemKey);
    }

    int deleteExpired(Instant cutoff) {
        return jdbc.update("delete from idempotency_keys where created_at < ?", Timestamp.from(cutoff));
    }

    record StoredResponse(String requestHash, int responseStatus, String responseBody, Instant createdAt) {}
}
