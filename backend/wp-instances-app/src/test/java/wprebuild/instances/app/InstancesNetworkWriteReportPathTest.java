package wprebuild.instances.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link InstancesNetworkWriteBenchmark#nextReportPath(Path, String)} (P6-62).
 *
 * <p>Callers: {@code InstancesNetworkWriteBenchmark.writeReport} (formal report naming) and this
 * class. No production data — {@code @TempDir} files hold synthetic markers {@code first}/{@code
 * second}.
 */
class InstancesNetworkWriteReportPathTest {

    @TempDir
    Path dir;

    @Test
    void nextReportPath_uses_base_name_when_absent() {
        Path path = InstancesNetworkWriteBenchmark.nextReportPath(dir, "instances-network-write-2026-12-04.md");
        assertThat(path).isEqualTo(dir.resolve("instances-network-write-2026-12-04.md"));
    }

    @Test
    void nextReportPath_uses_suffix_2_when_base_exists() throws IOException {
        Files.writeString(dir.resolve("instances-network-write-2026-12-04.md"), "first");
        Path path = InstancesNetworkWriteBenchmark.nextReportPath(dir, "instances-network-write-2026-12-04.md");
        assertThat(path).isEqualTo(dir.resolve("instances-network-write-2026-12-04-2.md"));
    }

    @Test
    void nextReportPath_uses_suffix_3_when_base_and_2_exist() throws IOException {
        Files.writeString(dir.resolve("instances-network-write-2026-12-04.md"), "first");
        Files.writeString(dir.resolve("instances-network-write-2026-12-04-2.md"), "second");
        Path path = InstancesNetworkWriteBenchmark.nextReportPath(dir, "instances-network-write-2026-12-04.md");
        assertThat(path).isEqualTo(dir.resolve("instances-network-write-2026-12-04-3.md"));
    }
}
