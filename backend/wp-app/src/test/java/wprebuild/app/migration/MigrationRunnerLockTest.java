package wprebuild.app.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.boot.DefaultApplicationArguments;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Session-level advisory lock around {@code wp.migrate.package} import (P10-09, ADR-017 §6).
 *
 * <p>GateGuard facts: Surefire {@code MigrationRunnerLockTest} via
 * tasks/P10/P10-09-migration-lock-upload-staging.md lines 29 and 49; Glob found no
 * MigrationRunnerLockTest; Testcontainers PostgreSQL, mock ProjectMigrator, and temp package dir
 * only; user asked {@code 完成 P10-09}.
 */
@Testcontainers
class MigrationRunnerLockTest {

    private static final String IN_PROGRESS = "另一个实例正在导入迁移包";

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @TempDir
    Path packageDirectory;

    private HikariDataSource dataSource;

    private ProjectMigrator migrator;

    @BeforeEach
    void setUp() {
        dataSource = dataSource();
        migrator = Mockito.mock(ProjectMigrator.class);
    }

    @AfterEach
    void tearDown() throws Exception {
        try {
            try (Connection connection = dataSource.getConnection()) {
                unlock(connection);
            }
        } finally {
            dataSource.close();
        }
    }

    @Test
    void held_lock_fails_startup_without_importing() throws Exception {
        when(migrator.importPackage(any(), anyBoolean())).thenReturn(new MigrationSummary(1, 0, 0, List.of()));
        try (Connection held = dataSource.getConnection()) {
            assertThat(tryLock(held)).isTrue();

            MigrationRunner runner = runner();

            assertThatThrownBy(() -> runner.run(new DefaultApplicationArguments()))
                    .isInstanceOf(MigrationStartupFailure.class)
                    .hasMessage(IN_PROGRESS);
            verify(migrator, never()).importPackage(any(), anyBoolean());
        }
    }

    @Test
    void import_succeeds_after_the_lock_is_released() throws Exception {
        when(migrator.importPackage(any(), anyBoolean())).thenReturn(new MigrationSummary(1, 2, 0, List.of()));
        try (Connection held = dataSource.getConnection()) {
            assertThat(tryLock(held)).isTrue();
            unlock(held);
        }

        runner().run(new DefaultApplicationArguments());

        verify(migrator).importPackage(packageDirectory, false);
    }

    @Test
    void failed_import_releases_the_lock() throws Exception {
        when(migrator.importPackage(any(), anyBoolean())).thenThrow(new IllegalStateException("import exploded"));

        assertThatThrownBy(() -> runner().run(new DefaultApplicationArguments()))
                .isInstanceOf(MigrationStartupFailure.class)
                .hasMessageContaining("import exploded");

        try (Connection connection = dataSource.getConnection()) {
            assertThat(tryLock(connection)).isTrue();
        }
    }

    private MigrationRunner runner() {
        return new MigrationRunner(migrator, dataSource, packageDirectory.toString(), false);
    }

    private static HikariDataSource dataSource() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(postgres.getJdbcUrl());
        config.setUsername(postgres.getUsername());
        config.setPassword(postgres.getPassword());
        config.setMaximumPoolSize(4);
        config.setPoolName("wp-migration-lock-test");
        return new HikariDataSource(config);
    }

    private static boolean tryLock(Connection connection) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("select pg_try_advisory_lock(?)")) {
            statement.setLong(1, MigrationRunner.MIGRATION_PACKAGE_LOCK);
            try (ResultSet rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                return rows.getBoolean(1);
            }
        }
    }

    private static void unlock(Connection connection) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("select pg_advisory_unlock(?)")) {
            statement.setLong(1, MigrationRunner.MIGRATION_PACKAGE_LOCK);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
            }
        }
    }
}
