package wprebuild.app.cluster;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import wprebuild.kernel.id.ProjectId;

/**
 * Looks up a live remote lease holder for request forwarding (ADR-017 §2). Results are cached for
 * at most one second. Failures are logged and treated as “handle locally”.
 *
 * <p>GateGuard facts: callers are {@code ProjectRoutingFilter} (forwardTarget) and
 * {@code ClusterConfig} bean {@code clusterDirectory}, plus ClusterDirectoryTest;
 * Glob found this existing ClusterDirectory.java and no duplicate; SQL on
 * {@code project_leases} (project_id, instance_id, expires_at, epoch) joined to
 * {@code cluster_instances} (instance_id, base_url, draining, heartbeat_at); no data
 * files; user asked {@code 完成 P10-03}.
 */
public final class ClusterDirectory {

    private static final Logger log = LoggerFactory.getLogger(ClusterDirectory.class);

    private static final String SQL = """
            select l.instance_id, c.base_url, extract(epoch from (l.expires_at - now())) as remain
              from project_leases l
              join cluster_instances c on c.instance_id = l.instance_id
             where l.project_id = ?
               and l.expires_at > now()
               and l.instance_id <> ?
               and c.draining = false
               and c.heartbeat_at > now() - (? * interval '1 millisecond')
               and c.base_url is not null
            """;

    private final DataSource dataSource;
    private final String instanceId;
    private final Duration leaseTtl;
    private final Cache<ProjectId, Optional<Holder>> cache;

    public ClusterDirectory(DataSource dataSource, String instanceId, Duration leaseTtl) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.instanceId = Objects.requireNonNull(instanceId, "instance id");
        this.leaseTtl = Objects.requireNonNull(leaseTtl, "lease ttl");
        if (instanceId.isBlank()) {
            throw new IllegalArgumentException("instance id must not be blank");
        }
        if (leaseTtl.isZero() || leaseTtl.isNegative()) {
            throw new IllegalArgumentException("lease ttl must be positive");
        }
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(1))
                .maximumSize(10_000)
                .build();
    }

    public Optional<Holder> forwardTarget(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        Optional<Holder> cached = cache.getIfPresent(projectId);
        if (cached != null) {
            return cached;
        }
        try {
            Optional<Holder> found = query(projectId);
            cache.put(projectId, found);
            return found;
        } catch (RuntimeException | SQLException failure) {
            log.warn("failed to look up forward target for project {}", projectId, failure);
            return Optional.empty();
        }
    }

    private Optional<Holder> query(ProjectId projectId) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(SQL)) {
            connection.setAutoCommit(true);
            statement.setObject(1, projectId.value());
            statement.setString(2, instanceId);
            statement.setLong(3, leaseTtl.toMillis());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                String address = rows.getString("base_url");
                if (address == null || address.isBlank()) {
                    return Optional.empty();
                }
                double remain = rows.getDouble("remain");
                long seconds = Math.max(1, (long) Math.ceil(remain));
                return Optional.of(new Holder(rows.getString("instance_id"), address, Duration.ofSeconds(seconds)));
            }
        }
    }

    public record Holder(String instanceId, String address, Duration remaining) {
        public Holder {
            Objects.requireNonNull(instanceId, "instance id");
            Objects.requireNonNull(address, "address");
            Objects.requireNonNull(remaining, "remaining");
            if (remaining.isNegative()) {
                throw new IllegalArgumentException("remaining must not be negative");
            }
        }

        long retryAfterSeconds() {
            return Math.max(1, remaining.toSeconds());
        }
    }
}
