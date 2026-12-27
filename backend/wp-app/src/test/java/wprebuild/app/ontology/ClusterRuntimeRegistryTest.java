package wprebuild.app.ontology;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.benmanes.caffeine.cache.Ticker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import wprebuild.app.cluster.ProjectOwnedElsewhereException;
import wprebuild.app.cluster.ProjectOwnership;
import wprebuild.app.cluster.ProjectOwnership.Ownership;
import wprebuild.app.cluster.ProjectOwnershipLost;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.runtime.ChangePipeline;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.runtime.ProjectWriteGate;

class ClusterRuntimeRegistryTest {

    @Test
    void get_skips_acquire_when_locally_held() {
        FakeOwnership ownership = new FakeOwnership();
        ownership.held = 1;
        CountingLoader loader = new CountingLoader();
        ProjectRuntimeRegistry registry = registry(loader, ownership);
        ProjectId projectId = ProjectId.random();

        registry.get(projectId);
        int afterLoad = ownership.acquires.get();
        registry.get(projectId);

        assertThat(loader.loads.get()).isEqualTo(1);
        assertThat(ownership.acquires.get()).isEqualTo(afterLoad);
    }

    @Test
    void owned_elsewhere_does_not_load() {
        FakeOwnership ownership = new FakeOwnership();
        ownership.next = new Ownership.OwnedElsewhere("other", "http://other", Duration.ofSeconds(3));
        CountingLoader loader = new CountingLoader();
        ProjectRuntimeRegistry registry = registry(loader, ownership);
        ProjectId projectId = ProjectId.random();

        assertThatThrownBy(() -> registry.get(projectId)).isInstanceOf(ProjectOwnedElsewhereException.class);
        assertThat(loader.loads.get()).isZero();
    }

    @Test
    void load_failure_releases_the_lease() {
        FakeOwnership ownership = new FakeOwnership();
        ProjectRuntimeRegistry registry = ProjectRuntimeRegistry.withLoader(
                id -> {
                    throw new IllegalStateException("load failed");
                },
                new RuntimeProperties(Duration.ofMinutes(30), 20, 500),
                Ticker.systemTicker(),
                new SimpleMeterRegistry(),
                ownership,
                true);
        ProjectId projectId = ProjectId.random();

        assertThatThrownBy(() -> registry.get(projectId)).hasMessageContaining("load failed");
        assertThat(ownership.released).containsEntry(projectId, 1L);
    }

    @Test
    void ownership_lost_causes_the_next_get_to_acquire_and_load_again() throws Exception {
        FakeOwnership ownership = new FakeOwnership();
        CountingLoader loader = new CountingLoader();
        ProjectRuntimeRegistry registry = registry(loader, ownership);
        ProjectId projectId = ProjectId.random();
        registry.get(projectId);
        ownership.held = 0;

        registry.onOwnershipLost(new ProjectOwnershipLost(projectId, ProjectOwnershipLost.Reason.LOCAL_EXPIRED));
        waitUntil(() -> loader.loads.get() == 1 && registry.peek(projectId).isEmpty());
        ownership.held = 0;
        ownership.next = new Ownership.Owned(2);

        registry.get(projectId);

        assertThat(loader.loads.get()).isEqualTo(2);
        assertThat(ownership.acquires.get()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void epoch_change_reloads() {
        FakeOwnership ownership = new FakeOwnership();
        CountingLoader loader = new CountingLoader();
        ProjectRuntimeRegistry registry = registry(loader, ownership);
        ProjectId projectId = ProjectId.random();
        registry.get(projectId);
        ownership.held = 0;
        ownership.next = new Ownership.Owned(2);

        registry.get(projectId);

        assertThat(loader.loads.get()).isEqualTo(2);
    }

    @Test
    void peek_is_empty_when_cached_epoch_does_not_match_held() {
        FakeOwnership ownership = new FakeOwnership();
        ProjectRuntimeRegistry registry = registry(new CountingLoader(), ownership);
        ProjectId projectId = ProjectId.random();
        registry.get(projectId);
        ownership.held = 2;

        assertThat(registry.peek(projectId)).isEmpty();
    }

    @Test
    void corrupted_reload_keeps_the_lease() {
        FakeOwnership ownership = new FakeOwnership();
        AtomicInteger loads = new AtomicInteger();
        ProjectRuntimeRegistry registry = ProjectRuntimeRegistry.withLoader(
                id -> {
                    int n = loads.incrementAndGet();
                    ProjectRuntime runtime = mock(ProjectRuntime.class);
                    when(runtime.isCorrupted()).thenReturn(n == 1);
                    when(runtime.head()).thenReturn(RevisionNumber.ZERO);
                    return new ProjectHandle(runtime, new ProjectWriteGate(), mock(ChangePipeline.class));
                },
                new RuntimeProperties(Duration.ofMinutes(30), 20, 500),
                Ticker.systemTicker(),
                new SimpleMeterRegistry(),
                ownership,
                true);
        ProjectId projectId = ProjectId.random();

        ProjectHandle handle = registry.get(projectId);

        assertThat(handle.runtime().isCorrupted()).isFalse();
        assertThat(loads.get()).isEqualTo(2);
        assertThat(ownership.released).isEmpty();
        assertThat(ownership.held).isEqualTo(1);
    }

    @Test
    void evict_releases_the_lease() throws Exception {
        FakeOwnership ownership = new FakeOwnership();
        ProjectRuntimeRegistry registry = registry(new CountingLoader(), ownership);
        ProjectId projectId = ProjectId.random();
        registry.get(projectId);

        registry.evict(projectId);

        waitUntil(() -> ownership.released.containsKey(projectId));
        assertThat(ownership.released.get(projectId)).isEqualTo(1L);
    }

    @Test
    void drain_evicts_on_the_calling_thread() {
        FakeOwnership ownership = new FakeOwnership();
        ProjectRuntimeRegistry registry = registry(new CountingLoader(), ownership);
        ProjectId projectId = ProjectId.random();
        registry.get(projectId);

        registry.onOwnershipLost(new ProjectOwnershipLost(projectId, ProjectOwnershipLost.Reason.DRAIN));

        assertThat(registry.peek(projectId)).isEmpty();
    }

    @Test
    void get_inside_a_generation_lock_is_rejected() {
        FakeOwnership ownership = new FakeOwnership();
        ProjectRuntimeRegistry registry = registry(new CountingLoader(), ownership);
        ProjectId projectId = ProjectId.random();
        ProjectHandle handle = registry.get(projectId);

        assertThatThrownBy(() -> handle.gate().generate(() -> registry.get(projectId)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("generation lock");
    }

    private static ProjectRuntimeRegistry registry(CountingLoader loader, FakeOwnership ownership) {
        return ProjectRuntimeRegistry.withLoader(
                loader,
                new RuntimeProperties(Duration.ofMinutes(30), 20, 500),
                Ticker.systemTicker(),
                new SimpleMeterRegistry(),
                ownership,
                true);
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("timed out");
    }

    private static final class CountingLoader implements java.util.function.Function<ProjectId, ProjectHandle> {
        private final AtomicInteger loads = new AtomicInteger();

        @Override
        public ProjectHandle apply(ProjectId projectId) {
            loads.incrementAndGet();
            ProjectRuntime runtime = mock(ProjectRuntime.class);
            when(runtime.isCorrupted()).thenReturn(false);
            when(runtime.head()).thenReturn(RevisionNumber.ZERO);
            return new ProjectHandle(runtime, new ProjectWriteGate(), mock(ChangePipeline.class));
        }
    }

    private static final class FakeOwnership implements ProjectOwnership {
        private final AtomicInteger acquires = new AtomicInteger();
        private final ConcurrentHashMap<ProjectId, Long> released = new ConcurrentHashMap<>();
        private volatile long held = 0;
        private volatile Ownership next = new Ownership.Owned(1);

        @Override
        public Ownership acquire(ProjectId projectId) {
            acquires.incrementAndGet();
            Ownership result = next;
            if (result instanceof Ownership.Owned owned) {
                held = owned.epoch();
            }
            return result;
        }

        @Override
        public OptionalLong heldEpoch(ProjectId projectId) {
            return held < 1 ? OptionalLong.empty() : OptionalLong.of(held);
        }

        @Override
        public void release(ProjectId projectId, long epoch) {
            released.put(projectId, epoch);
            held = 0;
        }
    }
}
