package wprebuild.app.ontology;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import com.github.benmanes.caffeine.cache.RemovalCause;
import com.github.benmanes.caffeine.cache.Scheduler;
import com.github.benmanes.caffeine.cache.Ticker;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import wprebuild.app.cluster.ClusterProperties;
import wprebuild.app.cluster.LocalProjectOwnership;
import wprebuild.app.cluster.ProjectOwnedElsewhereException;
import wprebuild.app.cluster.ProjectOwnership;
import wprebuild.app.cluster.ProjectOwnership.Ownership;
import wprebuild.app.cluster.ProjectOwnershipLost;
import wprebuild.kernel.id.ProjectId;

/**
 * Loads a project on demand and drops it after it has been idle (ADR-006, WP-8).
 *
 * <p>A corrupted runtime is removed and loaded again from the revision log.
 */
@Component
public final class ProjectRuntimeRegistry implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ProjectRuntimeRegistry.class);

    private final Function<ProjectId, ProjectHandle> loader;

    private final LoadingCache<ProjectId, ProjectHandle> cache;

    private final Timer loadTimer;

    private final ProjectOwnership ownership;

    private final boolean clusterMode;

    /** Last handle for each project, including one the cache has already dropped. */
    private final ConcurrentHashMap<ProjectId, ProjectHandle> active = new ConcurrentHashMap<>();

    private final ConcurrentHashMap<ProjectHandle, Long> handleEpochs = new ConcurrentHashMap<>();

    private final ThreadLocal<Long> loadingEpoch = new ThreadLocal<>();

    private final ExecutorService retirement = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("wp-runtime-retire-", 0).factory());

    @Autowired
    public ProjectRuntimeRegistry(
            ProjectRuntimeFactory factory,
            RuntimeProperties properties,
            Ticker ticker,
            ObjectProvider<MeterRegistry> meters,
            ProjectOwnership ownership,
            ClusterProperties cluster) {
        this(factory::create, properties, ticker, registry(meters), ownership, cluster.enabled());
    }

    private static MeterRegistry registry(ObjectProvider<MeterRegistry> meters) {
        Objects.requireNonNull(meters, "meters");
        return meters.getIfAvailable(SimpleMeterRegistry::new);
    }

    private ProjectRuntimeRegistry(
            Function<ProjectId, ProjectHandle> loader,
            RuntimeProperties properties,
            Ticker ticker,
            MeterRegistry meters,
            ProjectOwnership ownership,
            boolean clusterMode) {
        this.loader = Objects.requireNonNull(loader, "loader");
        Objects.requireNonNull(properties, "properties");
        Objects.requireNonNull(ticker, "ticker");
        Objects.requireNonNull(meters, "meters");
        this.ownership = Objects.requireNonNull(ownership, "ownership");
        this.clusterMode = clusterMode;
        this.loadTimer = Timer.builder("wp.runtime.load").register(meters);
        this.cache = Caffeine.newBuilder()
                .ticker(ticker)
                .scheduler(Scheduler.systemScheduler())
                .expireAfterAccess(properties.idleTimeout())
                .maximumSize(properties.maxLoaded())
                .removalListener(this::onRemoval)
                .build(this::load);
        Gauge.builder("wp.runtime.loaded", cache, value -> (double) value.estimatedSize())
                .register(meters);
    }

    /** Package-visible so tests can count loads and supply a fake ticker. */
    static ProjectRuntimeRegistry withLoader(
            Function<ProjectId, ProjectHandle> loader,
            RuntimeProperties properties,
            Ticker ticker,
            MeterRegistry meters) {
        return new ProjectRuntimeRegistry(loader, properties, ticker, meters, new LocalProjectOwnership(), false);
    }

    static ProjectRuntimeRegistry withLoader(
            Function<ProjectId, ProjectHandle> loader,
            RuntimeProperties properties,
            Ticker ticker,
            MeterRegistry meters,
            ProjectOwnership ownership,
            boolean clusterMode) {
        return new ProjectRuntimeRegistry(loader, properties, ticker, meters, ownership, clusterMode);
    }

    public ProjectHandle get(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        if (clusterMode && holdsAnyGenerationLock()) {
            throw new IllegalStateException(
                    "registry.get must not run while this thread holds a generation lock (ADR-017)");
        }
        OptionalLong held = ownership.heldEpoch(projectId);
        ProjectHandle cached = cache.getIfPresent(projectId);
        Long cachedEpoch = cached == null ? null : handleEpochs.get(cached);
        if (held.isPresent()
                && cached != null
                && !cached.runtime().isCorrupted()
                && cachedEpoch != null
                && cachedEpoch == held.getAsLong()) {
            return cached;
        }
        return switch (ownership.acquire(projectId)) {
            case Ownership.Owned(long epoch) -> loadOwned(projectId, epoch);
            case Ownership.OwnedElsewhere(String instanceId, String baseUrl, java.time.Duration retryAfter) ->
                throw new ProjectOwnedElsewhereException(projectId, instanceId, baseUrl, retryAfter);
        };
    }

    /**
     * The loaded runtime, if any. Does not load or retire a project, so the write thread can read
     * view deltas without replacing the instance it is still updating.
     */
    public Optional<ProjectHandle> peek(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        OptionalLong held = ownership.heldEpoch(projectId);
        if (held.isEmpty()) {
            return Optional.empty();
        }
        ProjectHandle handle = cache.getIfPresent(projectId);
        if (handle == null || handle.runtime().isCorrupted()) {
            return Optional.empty();
        }
        Long epoch = handleEpochs.get(handle);
        if (epoch == null || epoch != held.getAsLong()) {
            return Optional.empty();
        }
        return Optional.of(handle);
    }

    /** Project ids currently loaded and held on this instance. Does not load or acquire. */
    public Set<ProjectId> loadedIds() {
        Set<ProjectId> ids = new LinkedHashSet<>();
        for (ProjectId projectId : cache.asMap().keySet()) {
            if (peek(projectId).isPresent()) {
                ids.add(projectId);
            }
        }
        return Set.copyOf(ids);
    }

    @Order(Ordered.HIGHEST_PRECEDENCE)
    @EventListener
    void onOwnershipLost(ProjectOwnershipLost event) {
        Objects.requireNonNull(event, "event");
        if (event.reason() == ProjectOwnershipLost.Reason.DRAIN) {
            try {
                evict(event.projectId());
            } catch (RuntimeException failure) {
                log.warn("failed to evict project runtime {}", event.projectId(), failure);
            }
            return;
        }
        Thread.ofVirtual().name("wp-runtime-evict-", 0).start(() -> {
            try {
                evict(event.projectId());
            } catch (RuntimeException failure) {
                log.warn("failed to evict project runtime {}", event.projectId(), failure);
            }
        });
    }

    public void evict(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        retire(active.get(projectId));
        cache.invalidate(projectId);
    }

    @Override
    public void destroy() {
        retirement.shutdown();
    }

    private ProjectHandle current(ProjectId projectId) {
        cache.cleanUp();
        return cache.get(projectId);
    }

    private ProjectHandle loadOwned(ProjectId projectId, long epoch) {
        ProjectHandle cached = cache.getIfPresent(projectId);
        Long cachedEpoch = cached == null ? null : handleEpochs.get(cached);
        if (cached != null && cachedEpoch != null && cachedEpoch != epoch) {
            evict(projectId);
        }
        loadingEpoch.set(epoch);
        try {
            ProjectHandle handle = current(projectId);
            if (!handle.runtime().isCorrupted()) {
                return handle;
            }
            log.warn("reloading corrupted project runtime {}", projectId);
            handleEpochs.remove(handle);
            cache.asMap().remove(projectId, handle);
            ProjectHandle reloaded = current(projectId);
            if (reloaded.runtime().isCorrupted()) {
                throw new IllegalStateException("reloaded project runtime is corrupted: " + projectId);
            }
            return reloaded;
        } catch (RuntimeException failure) {
            ownership.release(projectId, epoch);
            throw failure;
        } finally {
            loadingEpoch.remove();
        }
    }

    private boolean holdsAnyGenerationLock() {
        for (ProjectHandle handle : active.values()) {
            if (handle.gate().holdsGenerationLock()) {
                return true;
            }
        }
        return false;
    }

    private ProjectHandle load(ProjectId projectId) {
        // ADR-006: an evicted handle may still be inside apply. Retire it under its generation
        // lock before reading the log, so that commit finishes first and then cannot write again.
        retire(active.get(projectId));
        ProjectHandle created = loadTimer.record(() -> loader.apply(projectId));
        if (created == null) {
            throw new IllegalStateException("project runtime loader returned null for " + projectId);
        }
        Long epoch = loadingEpoch.get();
        if (epoch == null) {
            if (clusterMode) {
                throw new IllegalStateException("cluster load requires a lease epoch for " + projectId);
            }
            epoch = 1L;
        }
        handleEpochs.put(created, epoch);
        active.put(projectId, created);
        return created;
    }

    private void onRemoval(ProjectId projectId, ProjectHandle handle, RemovalCause cause) {
        if (handle == null) {
            return;
        }
        if (cause.wasEvicted()) {
            log.info(
                    "evicted project runtime {} at revision {} ({})",
                    projectId,
                    handle.runtime().head().value(),
                    cause);
        }
        if (!cause.wasEvicted() && cause != RemovalCause.EXPLICIT) {
            return;
        }
        Long epoch = handleEpochs.remove(handle);
        try {
            retirement.execute(() -> {
                retire(handle);
                active.remove(projectId, handle);
                if (epoch != null && !sameEpochStillLoaded(projectId, handle, epoch)) {
                    ownership.release(projectId, epoch);
                }
            });
        } catch (RuntimeException failure) {
            log.warn("could not retire project runtime {}", projectId, failure);
        }
    }

    private boolean sameEpochStillLoaded(ProjectId projectId, ProjectHandle removed, long epoch) {
        ProjectHandle current = cache.getIfPresent(projectId);
        if (current == null || current == removed) {
            return false;
        }
        Long currentEpoch = handleEpochs.get(current);
        return currentEpoch != null && currentEpoch == epoch;
    }

    private static void retire(ProjectHandle handle) {
        if (handle == null || handle.runtime().isCorrupted()) {
            return;
        }
        handle.gate().generate(() -> {
            handle.runtime().markCorrupted();
            return null;
        });
    }
}
