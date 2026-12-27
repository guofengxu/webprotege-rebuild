package wprebuild.app.cluster;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import javax.sql.DataSource;
import org.springframework.jdbc.UncategorizedSQLException;
import wprebuild.kernel.id.ProjectId;

/**
 * Autocommit lease SQL (ADR-017 §1). Uses database time for expiry; records {@code nanoTime} before
 * taking a connection so local validity starts at statement issue.
 */
public final class JdbcProjectLeases {

    private static final String ACQUIRE_SQL = """
            insert into project_leases as l (project_id, instance_id, epoch, acquired_at, expires_at)
            values (?, ?, 1, now(), now() + (? * interval '1 millisecond'))
            on conflict (project_id) do update
               set instance_id = excluded.instance_id,
                   epoch       = l.epoch + 1,
                   acquired_at = now(),
                   expires_at  = excluded.expires_at
             where l.expires_at < now()
            returning epoch
            """;

    private static final String LOOKUP_SQL = """
            select l.instance_id, c.base_url, extract(epoch from (l.expires_at - now())) as remain
            from project_leases l
            left join cluster_instances c on c.instance_id = l.instance_id
            where l.project_id = ?
            """;

    private static final String RENEW_SQL = """
            update project_leases set expires_at = now() + (? * interval '1 millisecond')
             where instance_id = ? and project_id = any(?) and epoch = any(?) and expires_at > now()
            returning project_id
            """;

    private static final String RELEASE_SQL = """
            update project_leases set expires_at = now()
             where project_id = ? and instance_id = ? and epoch = ?
            """;

    private final DataSource dataSource;
    private final String instanceId;
    private final Duration leaseTtl;
    private final LongSupplier nanoTime;
    private volatile boolean failMarkDraining;

    public JdbcProjectLeases(DataSource dataSource, String instanceId, Duration leaseTtl) {
        this(dataSource, instanceId, leaseTtl, System::nanoTime);
    }

    JdbcProjectLeases(DataSource dataSource, String instanceId, Duration leaseTtl, LongSupplier nanoTime) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.instanceId = Objects.requireNonNull(instanceId, "instance id");
        this.leaseTtl = Objects.requireNonNull(leaseTtl, "lease ttl");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        if (instanceId.isBlank()) {
            throw new IllegalArgumentException("instance id must not be blank");
        }
        if (leaseTtl.isZero() || leaseTtl.isNegative()) {
            throw new IllegalArgumentException("lease ttl must be positive");
        }
    }

    public String instanceId() {
        return instanceId;
    }

    public Issued<OptionalLong> tryAcquire(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        return autocommit((connection, issuedAt) -> {
            try (PreparedStatement statement = connection.prepareStatement(ACQUIRE_SQL)) {
                statement.setObject(1, projectId.value());
                statement.setString(2, instanceId);
                statement.setLong(3, leaseTtl.toMillis());
                try (ResultSet rows = statement.executeQuery()) {
                    if (rows.next()) {
                        return new Issued<>(OptionalLong.of(rows.getLong("epoch")), issuedAt);
                    }
                    return new Issued<>(OptionalLong.empty(), issuedAt);
                }
            }
        });
    }

    public Optional<Holder> findHolder(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        Issued<Optional<Holder>> issued = autocommit((connection, issuedAt) -> {
            try (PreparedStatement statement = connection.prepareStatement(LOOKUP_SQL)) {
                statement.setObject(1, projectId.value());
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        return new Issued<Optional<Holder>>(Optional.empty(), issuedAt);
                    }
                    double remain = rows.getDouble("remain");
                    long seconds = Math.max(1, (long) Math.ceil(remain));
                    return new Issued<Optional<Holder>>(
                            Optional.of(new Holder(
                                    rows.getString("instance_id"),
                                    rows.getString("base_url"),
                                    Duration.ofSeconds(seconds))),
                            issuedAt);
                }
            }
        });
        return issued.value();
    }

    public Issued<Set<ProjectId>> renew(Collection<HeldLease> held) {
        Objects.requireNonNull(held, "held");
        if (held.isEmpty()) {
            return new Issued<>(Set.of(), nanoTime.getAsLong());
        }
        List<HeldLease> snapshot = List.copyOf(held);
        return autocommit((connection, issuedAt) -> {
            UUID[] ids = snapshot.stream().map(item -> item.projectId().value()).toArray(UUID[]::new);
            Long[] epochs = snapshot.stream().map(HeldLease::epoch).toArray(Long[]::new);
            Array idArray = connection.createArrayOf("uuid", ids);
            Array epochArray = connection.createArrayOf("int8", epochs);
            try (PreparedStatement statement = connection.prepareStatement(RENEW_SQL)) {
                statement.setLong(1, leaseTtl.toMillis());
                statement.setString(2, instanceId);
                statement.setArray(3, idArray);
                statement.setArray(4, epochArray);
                Set<ProjectId> renewed = new LinkedHashSet<>();
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        renewed.add(new ProjectId(rows.getObject("project_id", UUID.class)));
                    }
                }
                return new Issued<>(Set.copyOf(renewed), issuedAt);
            } finally {
                idArray.free();
                epochArray.free();
            }
        });
    }

    public void release(ProjectId projectId, long epoch) {
        Objects.requireNonNull(projectId, "project id");
        if (epoch < 1) {
            throw new IllegalArgumentException("epoch must be >= 1");
        }
        autocommit((connection, issuedAt) -> {
            try (PreparedStatement statement = connection.prepareStatement(RELEASE_SQL)) {
                statement.setObject(1, projectId.value());
                statement.setString(2, instanceId);
                statement.setLong(3, epoch);
                statement.executeUpdate();
                return new Issued<>(null, issuedAt);
            }
        });
    }

    public void register(String baseUrl) {
        Objects.requireNonNull(baseUrl, "base url");
        autocommit((connection, issuedAt) -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    insert into cluster_instances (instance_id, base_url, started_at, heartbeat_at, draining)
                    values (?, ?, now(), now(), false)
                    on conflict (instance_id) do update
                       set base_url = excluded.base_url, heartbeat_at = now(), draining = false
                    """)) {
                statement.setString(1, instanceId);
                statement.setString(2, baseUrl);
                statement.executeUpdate();
                return new Issued<>(null, issuedAt);
            }
        });
    }

    public void heartbeat() {
        autocommit((connection, issuedAt) -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "update cluster_instances set heartbeat_at = now() where instance_id = ?")) {
                statement.setString(1, instanceId);
                statement.executeUpdate();
                return new Issued<>(null, issuedAt);
            }
        });
    }

    void failMarkDraining(boolean fail) {
        this.failMarkDraining = fail;
    }

    public void markDraining() {
        if (failMarkDraining) {
            throw new IllegalStateException("mark draining disabled by test");
        }
        autocommit((connection, issuedAt) -> {
            try (PreparedStatement statement =
                    connection.prepareStatement("update cluster_instances set draining = true where instance_id = ?")) {
                statement.setString(1, instanceId);
                statement.executeUpdate();
                return new Issued<>(null, issuedAt);
            }
        });
    }

    public void deleteInstance() {
        autocommit((connection, issuedAt) -> {
            try (PreparedStatement statement =
                    connection.prepareStatement("delete from cluster_instances where instance_id = ?")) {
                statement.setString(1, instanceId);
                statement.executeUpdate();
                return new Issued<>(null, issuedAt);
            }
        });
    }

    public void deleteStaleInstances(Duration olderThan) {
        Objects.requireNonNull(olderThan, "olderThan");
        autocommit((connection, issuedAt) -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    delete from cluster_instances
                     where heartbeat_at < now() - (? * interval '1 millisecond')
                       and instance_id <> ?
                    """)) {
                statement.setLong(1, olderThan.toMillis());
                statement.setString(2, instanceId);
                statement.executeUpdate();
                return new Issued<>(null, issuedAt);
            }
        });
    }

    private <T> Issued<T> autocommit(Work<T> work) {
        long issuedAt = nanoTime.getAsLong();
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(true);
            return work.run(connection, issuedAt);
        } catch (SQLException ex) {
            throw new UncategorizedSQLException("cluster lease", null, ex);
        }
    }

    @FunctionalInterface
    private interface Work<T> {
        Issued<T> run(Connection connection, long issuedAt) throws SQLException;
    }

    public record Issued<T>(T value, long issuedAtNanos) {}

    public record HeldLease(ProjectId projectId, long epoch) {
        public HeldLease {
            Objects.requireNonNull(projectId, "project id");
            if (epoch < 1) {
                throw new IllegalArgumentException("epoch must be >= 1");
            }
        }
    }

    public record Holder(String instanceId, String baseUrl, Duration retryAfter) {
        public Holder {
            Objects.requireNonNull(instanceId, "instance id");
            Objects.requireNonNull(retryAfter, "retry after");
        }
    }
}
