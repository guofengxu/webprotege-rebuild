package wprebuild.app.ontology;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import com.github.benmanes.caffeine.cache.RemovalCause;
import com.github.benmanes.caffeine.cache.Scheduler;
import com.github.benmanes.caffeine.cache.Ticker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import wprebuild.app.cluster.ClusterProperties;
import wprebuild.app.revision.OutboxRetryLater;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.runtime.ProjectRuntime;

/**
 * Read a project's runtime at a minimum revision without taking a lease (ADR-017 §7).
 *
 * <p>The handle passed to {@code reader} is for reading only. Callers must not write through it:
 * a detached runtime has no post-commit listeners and is not the single writer (ADR-006).
 */
@Component
public final class ProjectReadAccess implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ProjectReadAccess.class);

    static final int RETRY_WARN_THRESHOLD = 10;

    private final ProjectRuntimeRegistry registry;

    private final ProjectRuntimeFactory factory;

    private final boolean clusterMode;

    private final int detachedMax;

    private final LoadingCache<ProjectId, ProjectHandle> detached;

    /** Access order for the size bound; Caffeine's TinyLFU is not strict FIFO for size 2. */
    private final LinkedHashSet<ProjectId> detachedOrder = new LinkedHashSet<>();

    private final Timer loadTimer;

    private final Counter reloadCounter;

    private final Counter retryLaterCounter;

    private final ConcurrentHashMap<ProjectId, Integer> consecutiveRetries = new ConcurrentHashMap<>();

    @Autowired
    public ProjectReadAccess(
            ProjectRuntimeRegistry registry,
            ProjectRuntimeFactory factory,
            RuntimeProperties properties,
            Ticker ticker,
            ObjectProvider<MeterRegistry> meters,
            ClusterProperties cluster) {
        this(registry, factory, properties, ticker, registry(meters), cluster);
    }

    ProjectReadAccess(
            ProjectRuntimeRegistry registry,
            ProjectRuntimeFactory factory,
            RuntimeProperties properties,
            Ticker ticker,
            MeterRegistry meters,
            ClusterProperties cluster) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.factory = Objects.requireNonNull(factory, "factory");
        Objects.requireNonNull(properties, "properties");
        Objects.requireNonNull(ticker, "ticker");
        Objects.requireNonNull(meters, "meters");
        Objects.requireNonNull(cluster, "cluster");
        this.clusterMode = cluster.enabled();
        this.detachedMax = properties.detachedMax();
        this.loadTimer = Timer.builder("wp.runtime.detached.load").register(meters);
        this.reloadCounter = Counter.builder("wp.runtime.detached.reload").register(meters);
        this.retryLaterCounter =
                Counter.builder("wp.runtime.detached.retry_later").register(meters);
        this.detached = Caffeine.newBuilder()
                .ticker(ticker)
                .scheduler(Scheduler.systemScheduler())
                .expireAfterAccess(properties.detachedIdle())
                .executor(Runnable::run)
                .removalListener(this::onRemoval)
                .build(this::loadDetached);
    }

    private static MeterRegistry registry(ObjectProvider<MeterRegistry> meters) {
        Objects.requireNonNull(meters, "meters");
        return meters.getIfAvailable(SimpleMeterRegistry::new);
    }

    /**
     * Runs {@code reader} under the handle's read lock once the runtime head is at least {@code
     * minRevision}.
     */
    public <T> T readAtLeast(ProjectId projectId, long minRevision, Function<ProjectHandle, T> reader) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(reader, "reader");
        if (minRevision < 0) {
            throw new IllegalArgumentException("minRevision must be >= 0");
        }
        if (!clusterMode) {
            return readOwned(registry.get(projectId), projectId, minRevision, reader);
        }
        Optional<ProjectHandle> held = registry.peek(projectId);
        if (held.isPresent()) {
            return readOwned(held.get(), projectId, minRevision, reader);
        }
        return readDetached(projectId, minRevision, reader);
    }

    /** Package-visible so tests can force idle expiry. */
    void cleanUpDetached() {
        detached.cleanUp();
    }

    /** Insertion order of cached detached runtimes; used by the size-bound test. */
    List<ProjectId> detachedKeys() {
        synchronized (detachedOrder) {
            return List.copyOf(detachedOrder);
        }
    }

    @Override
    public void destroy() {
        detached.invalidateAll();
        detached.cleanUp();
    }

    private <T> T readOwned(
            ProjectHandle handle, ProjectId projectId, long minRevision, Function<ProjectHandle, T> reader) {
        return handle.gate().read(() -> {
            long head = requireUsable(handle, projectId);
            if (head < minRevision) {
                noteRetryLater(projectId, minRevision, head, false);
                throw new OutboxRetryLater("waiting for runtime head " + head + " to reach " + minRevision);
            }
            consecutiveRetries.remove(projectId);
            return reader.apply(handle);
        });
    }

    private <T> T readDetached(ProjectId projectId, long minRevision, Function<ProjectHandle, T> reader) {
        ProjectHandle handle = getDetached(projectId);
        Read<T> first = tryRead(handle, projectId, minRevision, reader);
        if (!first.stale) {
            return first.value;
        }
        detached.asMap().remove(projectId, handle);
        reloadCounter.increment();
        handle = getDetached(projectId);
        Read<T> second = tryRead(handle, projectId, minRevision, reader);
        if (!second.stale) {
            return second.value;
        }
        noteRetryLater(projectId, minRevision, second.head, true);
        throw new OutboxRetryLater("detached runtime head " + second.head + " has not reached " + minRevision);
    }

    private <T> Read<T> tryRead(
            ProjectHandle handle, ProjectId projectId, long minRevision, Function<ProjectHandle, T> reader) {
        return handle.gate().read(() -> {
            ProjectRuntime runtime = handle.runtime();
            if (runtime.isCorrupted()) {
                return Read.stale(runtime.head().value());
            }
            long head = runtime.head().value();
            if (head < minRevision) {
                return Read.stale(head);
            }
            consecutiveRetries.remove(projectId);
            return Read.fresh(reader.apply(handle), head);
        });
    }

    private static long requireUsable(ProjectHandle handle, ProjectId projectId) {
        ProjectRuntime runtime = handle.runtime();
        if (runtime.isCorrupted()) {
            throw new IllegalStateException("project runtime is corrupted: " + projectId);
        }
        return runtime.head().value();
    }

    private void noteRetryLater(ProjectId projectId, long minRevision, long head, boolean detachedPath) {
        if (detachedPath) {
            retryLaterCounter.increment();
        }
        int count = consecutiveRetries.merge(projectId, 1, Integer::sum);
        if (count == RETRY_WARN_THRESHOLD || (count > RETRY_WARN_THRESHOLD && count % RETRY_WARN_THRESHOLD == 0)) {
            log.warn("outbox waiting for project {} revision {} (head {})", projectId, minRevision, head);
        }
    }

    private ProjectHandle getDetached(ProjectId projectId) {
        ProjectHandle handle = detached.get(projectId);
        remember(projectId);
        return handle;
    }

    private void remember(ProjectId projectId) {
        List<ProjectId> evict = new ArrayList<>();
        synchronized (detachedOrder) {
            detachedOrder.remove(projectId);
            detachedOrder.add(projectId);
            while (detachedOrder.size() > detachedMax) {
                ProjectId oldest = detachedOrder.iterator().next();
                detachedOrder.remove(oldest);
                if (!oldest.equals(projectId)) {
                    evict.add(oldest);
                }
            }
        }
        for (ProjectId oldest : evict) {
            synchronized (detachedOrder) {
                if (detachedOrder.contains(oldest)) {
                    continue;
                }
            }
            detached.invalidate(oldest);
        }
    }

    private ProjectHandle loadDetached(ProjectId projectId) {
        ProjectHandle created = loadTimer.record(() -> factory.createDetached(projectId));
        if (created == null) {
            throw new IllegalStateException("detached runtime loader returned null for " + projectId);
        }
        return created;
    }

    private void onRemoval(ProjectId projectId, ProjectHandle handle, RemovalCause cause) {
        synchronized (detachedOrder) {
            ProjectHandle current = detached.getIfPresent(projectId);
            if (current == null || current == handle) {
                detachedOrder.remove(projectId);
            }
        }
        if (handle == null) {
            return;
        }
        if (!cause.wasEvicted() && cause != RemovalCause.EXPLICIT) {
            return;
        }
        if (handle.runtime().isCorrupted()) {
            return;
        }
        try {
            handle.gate().generate(() -> {
                handle.gate().applyExclusive(() -> handle.runtime().markCorrupted());
                return null;
            });
        } catch (RuntimeException failure) {
            log.warn("could not retire detached runtime {}", projectId, failure);
        }
    }

    private record Read<T>(T value, boolean stale, long head) {

        static <T> Read<T> fresh(T value, long head) {
            return new Read<>(value, false, head);
        }

        static <T> Read<T> stale(long head) {
            return new Read<>(null, true, head);
        }
    }
}
