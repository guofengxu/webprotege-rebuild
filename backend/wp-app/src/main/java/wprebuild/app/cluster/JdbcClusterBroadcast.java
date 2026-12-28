package wprebuild.app.cluster;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.UncategorizedSQLException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Sends {@code pg_notify('wp_cluster', …)} (ADR-017 §5). */
final class JdbcClusterBroadcast implements ClusterBroadcast {

    static final int MAX_BYTES = 7000;

    private static final String NOTIFY_SQL = "select pg_notify('wp_cluster', ?)";

    private final DataSource dataSource;
    private final String origin;
    private final ClusterMeters meters;
    private final JsonMapper json;

    JdbcClusterBroadcast(DataSource dataSource, String origin, ClusterMeters meters, JsonMapper json) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.origin = Objects.requireNonNull(origin, "origin");
        this.meters = Objects.requireNonNull(meters, "meters");
        this.json = Objects.requireNonNull(json, "json");
        if (origin.isBlank()) {
            throw new IllegalArgumentException("origin must not be blank");
        }
    }

    @Override
    public void publish(String type, String payload) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(payload, "payload");
        if (type.isBlank()) {
            throw new IllegalArgumentException("type must not be blank");
        }
        String body;
        try {
            body = json.writeValueAsString(new Envelope(type, origin, payload));
        } catch (JacksonException failed) {
            throw new IllegalArgumentException("cluster notification could not be encoded", failed);
        }
        int bytes = body.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_BYTES) {
            throw new IllegalArgumentException(
                    "cluster notification exceeds " + MAX_BYTES + " bytes after encoding (" + bytes + ")");
        }
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(NOTIFY_SQL)) {
            connection.setAutoCommit(true);
            statement.setString(1, body);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
            }
            meters.broadcastSent(type);
        } catch (SQLException ex) {
            meters.broadcastSendFailed();
            throw new UncategorizedSQLException("cluster broadcast", NOTIFY_SQL, ex);
        }
    }

    private record Envelope(String type, String origin, String payload) {}
}
