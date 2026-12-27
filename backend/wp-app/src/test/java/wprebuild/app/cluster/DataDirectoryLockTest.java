package wprebuild.app.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DataDirectoryLockTest {

    private static final String MESSAGE = "数据目录已被另一个进程使用，每个实例必须使用独占的 wp.data-dir";

    @TempDir
    Path temp;

    @Test
    void second_lock_on_the_same_directory_fails_with_the_in_use_message() throws Exception {
        Path dir = Files.createDirectories(temp.resolve("shared"));
        DataDirectoryLock first = new DataDirectoryLock(dir);
        first.afterPropertiesSet();
        try {
            DataDirectoryLock second = new DataDirectoryLock(dir);
            assertThatThrownBy(second::afterPropertiesSet)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(MESSAGE);
        } finally {
            first.destroy();
        }
    }

    @Test
    void different_directories_do_not_interfere() throws Exception {
        DataDirectoryLock first = new DataDirectoryLock(Files.createDirectories(temp.resolve("a")));
        DataDirectoryLock other = new DataDirectoryLock(Files.createDirectories(temp.resolve("b")));
        first.afterPropertiesSet();
        try {
            other.afterPropertiesSet();
            other.destroy();
        } finally {
            first.destroy();
        }
        assertThat(Files.exists(temp.resolve("a").resolve(".instance.lock"))).isTrue();
        assertThat(Files.exists(temp.resolve("b").resolve(".instance.lock"))).isTrue();
    }
}
