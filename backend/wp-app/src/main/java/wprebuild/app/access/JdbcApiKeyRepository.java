package wprebuild.app.access;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import wprebuild.kernel.id.UserId;

/** {@code api_keys}. Rows store {@code key_sha256} and never the plaintext. */
@Repository
class JdbcApiKeyRepository {

    private final JdbcClient jdbc;

    JdbcApiKeyRepository(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    Instant insert(UUID keyId, UserId userId, String name, byte[] digest, ApiKeyScope scope) {
        return jdbc.sql("""
                        insert into api_keys (key_id, user_id, name, key_sha256, scope)
                        values (?, ?, ?, ?, ?)
                        returning created_at
                        """)
                .param(keyId)
                .param(userId.value())
                .param(name)
                .param(digest)
                .param(scope.name())
                .query((rs, row) -> instant(rs, "created_at"))
                .single();
    }

    /** Marks the key used and returns its owner, id, and scope. An unknown digest updates nothing. */
    Optional<AuthenticatedKey> authenticate(byte[] digest) {
        return jdbc.sql("""
                        update api_keys
                        set last_used_at = now()
                        where key_sha256 = ?
                        returning key_id, user_id, scope
                        """)
                .param(digest)
                .query((rs, row) -> new AuthenticatedKey(
                        rs.getObject("key_id", UUID.class),
                        new UserId(rs.getString("user_id")),
                        ApiKeyScope.valueOf(rs.getString("scope"))))
                .optional();
    }

    List<ApiKeyInfo> list(UserId userId) {
        return List.copyOf(jdbc.sql("""
                        select key_id, name, scope, created_at, last_used_at
                        from api_keys
                        where user_id = ?
                        order by created_at desc, key_id
                        """)
                .param(userId.value())
                .query((rs, row) -> new ApiKeyInfo(
                        rs.getObject("key_id", UUID.class),
                        rs.getString("name"),
                        ApiKeyScope.valueOf(rs.getString("scope")),
                        instant(rs, "created_at"),
                        instant(rs, "last_used_at")))
                .list());
    }

    Map<UUID, String> namesById(Set<UUID> keyIds) {
        Objects.requireNonNull(keyIds, "key ids");
        if (keyIds.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = List.copyOf(keyIds);
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        var spec = jdbc.sql("select key_id, name from api_keys where key_id in (" + placeholders + ")");
        for (UUID id : ids) {
            spec = spec.param(id);
        }
        Map<UUID, String> names = new LinkedHashMap<>();
        spec.query((rs, row) -> {
                    names.put(rs.getObject("key_id", UUID.class), rs.getString("name"));
                    return 0;
                })
                .list();
        return Map.copyOf(names);
    }

    int delete(UserId userId, UUID keyId) {
        return jdbc.sql("delete from api_keys where key_id = ? and user_id = ?")
                .param(keyId)
                .param(userId.value())
                .update();
    }

    int deleteAll(UserId userId) {
        return jdbc.sql("delete from api_keys where user_id = ?")
                .param(userId.value())
                .update();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
