package wprebuild.app.migration;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.stereotype.Component;

/**
 * Imports {@code wp.migrate.package} during startup. A failed import aborts startup so the process
 * status is non-zero. An empty property leaves the server alone.
 *
 * <p>GateGuard facts: Spring ApplicationRunner and MigrationRunnerLockTest construct this class;
 * Glob found this file; no production data files; user asked {@code 完成 P10-09}.
 */
@Component
public class MigrationRunner implements ApplicationRunner {

    /**
     * Session-level {@code pg_try_advisory_lock} key while importing {@code wp.migrate.package}.
     * Distinct from {@code JdbcRevisionCommitOutbox.OUTBOX_COMMIT_ORDER_LOCK} and
     * {@code ProjectionWriter.PROJECTION_LOCK_SALT}.
     */
    static final long MIGRATION_PACKAGE_LOCK = 0x5750_4D49_4750_4B47L; // WP_MIGPKG

    private static final Logger log = LoggerFactory.getLogger(MigrationRunner.class);

    private final ProjectMigrator migrator;

    private final DataSource dataSource;

    private final String packageDirectory;

    private final boolean replace;

    public MigrationRunner(
            ProjectMigrator migrator,
            DataSource dataSource,
            @Value("${wp.migrate.package:}") String packageDirectory,
            @Value("${wp.migrate.replace:false}") boolean replace) {
        this.migrator = Objects.requireNonNull(migrator, "migrator");
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.packageDirectory = packageDirectory == null ? "" : packageDirectory.strip();
        this.replace = replace;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (packageDirectory.isEmpty()) {
            return;
        }
        Path directory = Path.of(packageDirectory);
        try (Connection lockConnection = dataSource.getConnection()) {
            boolean held = false;
            try {
                held = tryAdvisoryLock(lockConnection);
                if (!held) {
                    throw new MigrationStartupFailure("另一个实例正在导入迁移包");
                }
                importPackage(directory);
            } catch (SQLException ex) {
                abort(lockConnection);
                throw new MigrationStartupFailure(new RuntimeException("migration lock failed", ex));
            } finally {
                if (held) {
                    unlockOrAbort(lockConnection);
                }
            }
        } catch (SQLException ex) {
            throw new MigrationStartupFailure(new RuntimeException("migration lock failed", ex));
        }
    }

    private void importPackage(Path directory) {
        try {
            MigrationSummary summary = migrator.importPackage(directory, replace);
            log.info(
                    "migration imported {} projects, {} revisions, {} new users, {} warnings from {}",
                    summary.projects(),
                    summary.revisions(),
                    summary.usersCreated(),
                    summary.warnings().size(),
                    directory);
        } catch (InvalidMigrationPackageException ex) {
            log.error("migration failed: {}", ex.getMessage(), ex);
            throw ex;
        } catch (RuntimeException ex) {
            log.error("migration failed", ex);
            throw new MigrationStartupFailure(ex);
        }
    }

    private static boolean tryAdvisoryLock(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select pg_try_advisory_lock(?)")) {
            statement.setLong(1, MIGRATION_PACKAGE_LOCK);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("pg_try_advisory_lock returned no rows");
                }
                return rows.getBoolean(1);
            }
        }
    }

    private static void unlockOrAbort(Connection connection) {
        try (PreparedStatement statement = connection.prepareStatement("select pg_advisory_unlock(?)")) {
            statement.setLong(1, MIGRATION_PACKAGE_LOCK);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next() || !rows.getBoolean(1)) {
                    log.warn("migration package lock was not held on unlock");
                    abort(connection);
                }
            }
        } catch (SQLException ex) {
            log.warn("could not release migration package lock", ex);
            abort(connection);
        }
    }

    private static void abort(Connection connection) {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException ex) {
            log.warn("could not abort migration lock connection", ex);
        }
    }
}

/** Startup failure that is not already an {@link InvalidMigrationPackageException}. Exit status is 1. */
final class MigrationStartupFailure extends RuntimeException implements ExitCodeGenerator {

    MigrationStartupFailure(String message) {
        super(message);
    }

    MigrationStartupFailure(RuntimeException cause) {
        super(cause.getMessage() == null ? "migration failed" : cause.getMessage(), cause);
    }

    @Override
    public int getExitCode() {
        return 1;
    }
}
