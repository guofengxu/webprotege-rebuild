package wprebuild.app.cluster;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;

/**
 * Exclusive lock on {@code ${wp.data-dir}/.instance.lock} (ADR-017 §4).
 *
 * <p>GateGuard facts: ClusterConfig always registers this bean; DataDirectoryLockTest constructs it
 * directly; Glob found none; lock file {@code .instance.lock}; user asked {@code 完成 P10-02}.
 */
public final class DataDirectoryLock implements InitializingBean, DisposableBean {

    static final String IN_USE_MESSAGE = "数据目录已被另一个进程使用，每个实例必须使用独占的 wp.data-dir";

    private final Path dataDir;
    private FileChannel channel;
    private FileLock lock;

    public DataDirectoryLock(Path dataDir) {
        this.dataDir = Objects.requireNonNull(dataDir, "wp.data-dir");
        if (dataDir.toString().isBlank()) {
            throw new IllegalArgumentException("wp.data-dir must not be blank");
        }
    }

    @Override
    public void afterPropertiesSet() {
        try {
            Files.createDirectories(dataDir);
            channel = FileChannel.open(
                    dataDir.resolve(".instance.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException overlapping) {
                closeQuietly();
                throw new IllegalStateException(IN_USE_MESSAGE, overlapping);
            }
            if (lock == null) {
                closeQuietly();
                throw new IllegalStateException(IN_USE_MESSAGE);
            }
        } catch (IOException io) {
            closeQuietly();
            throw new IllegalStateException("could not lock wp.data-dir " + dataDir, io);
        }
    }

    @Override
    public void destroy() {
        closeQuietly();
    }

    private void closeQuietly() {
        FileLock held = lock;
        lock = null;
        if (held != null) {
            try {
                held.release();
            } catch (IOException ignored) {
                // Closing the channel releases the lock.
            }
        }
        FileChannel open = channel;
        channel = null;
        if (open != null) {
            try {
                open.close();
            } catch (IOException ignored) {
                // Best effort on shutdown.
            }
        }
    }
}
