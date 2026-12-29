package wprebuild.app.ontology.upload;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;
import wprebuild.app.cluster.DataDirectoryLock;
import wprebuild.app.ontology.UploadProperties;

/**
 * Startup cleanup of leftover UUID staging files and default directory under {@code wp.data-dir}
 * (P10-09, ADR-017 §6).
 *
 * <p>GateGuard facts: Surefire {@code UploadStagingCleanupTest} via
 * tasks/P10/P10-09-migration-lock-upload-staging.md lines 30 and 49; Glob found UploadStagingTest
 * (P6-27 stage/find/TTL) but no UploadStagingCleanupTest; temp files named UUID strings or
 * {@code notes.txt} with synthetic contents {@code stale-a}/{@code keep}; user asked {@code 完成 P10-09}.
 */
class UploadStagingCleanupTest {

    @TempDir
    Path temp;

    @Test
    void constructor_deletes_uuid_named_files_and_keeps_other_names() throws Exception {
        Path stagingDir = Files.createDirectories(temp.resolve("upload-staging"));
        UUID leftoverA = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        UUID leftoverB = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
        Files.writeString(stagingDir.resolve(leftoverA.toString()), "stale-a");
        Files.writeString(stagingDir.resolve(leftoverB.toString()), "stale-b");
        Files.writeString(stagingDir.resolve("notes.txt"), "keep");
        Files.createDirectories(stagingDir.resolve("cccccccc-cccc-cccc-cccc-cccccccccccc"));

        UploadStaging staging = new UploadStaging(
                new UploadProperties(DataSize.ofMegabytes(200), stagingDir, Duration.ofMinutes(30)),
                Clock.systemUTC(),
                false);
        try {
            assertThat(stagingDir.resolve(leftoverA.toString())).doesNotExist();
            assertThat(stagingDir.resolve(leftoverB.toString())).doesNotExist();
            assertThat(stagingDir.resolve("notes.txt")).exists().hasContent("keep");
            assertThat(stagingDir.resolve("cccccccc-cccc-cccc-cccc-cccccccccccc"))
                    .isDirectory();
            assertThat(stagingDir).isDirectory();
        } finally {
            staging.destroy();
        }
    }

    @Test
    void default_staging_dir_is_under_data_dir_when_staging_dir_is_not_set() {
        Path dataDir = temp.resolve("instance-data");
        new ApplicationContextRunner()
                .withUserConfiguration(UploadPropertiesConfig.class)
                .withPropertyValues("wp.data-dir=" + dataDir.toAbsolutePath())
                .run(context -> {
                    UploadProperties properties = context.getBean(UploadProperties.class);
                    assertThat(properties.stagingDir()).isNull();
                    DataDirectoryLock lock = new DataDirectoryLock(dataDir);
                    lock.afterPropertiesSet();
                    try {
                        UploadStaging staging = new UploadStaging(properties, Clock.systemUTC(), dataDir);
                        try {
                            assertThat(dataDir.resolve("upload-staging")).isDirectory();
                        } finally {
                            staging.destroy();
                        }
                    } finally {
                        lock.destroy();
                    }
                });
    }

    @Configuration
    @EnableConfigurationProperties(UploadProperties.class)
    static class UploadPropertiesConfig {}
}
