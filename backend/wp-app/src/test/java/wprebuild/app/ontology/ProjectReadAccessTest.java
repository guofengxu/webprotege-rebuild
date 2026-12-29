package wprebuild.app.ontology;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.benmanes.caffeine.cache.Ticker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import wprebuild.app.access.AccessService;
import wprebuild.app.cluster.ClusterInstanceId;
import wprebuild.app.cluster.ClusterProperties;
import wprebuild.app.events.ProjectEventHub;
import wprebuild.app.revision.OutboxRetryLater;
import wprebuild.app.search.ProjectSearchIndex;
import wprebuild.app.support.DatabaseTest;
import wprebuild.app.support.TestData;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.codec.OfnZipSnapshotCodec;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.revision.InMemoryRevisionLog;
import wprebuild.kernel.revision.InMemorySnapshotStore;
import wprebuild.kernel.runtime.ChangeContext;
import wprebuild.kernel.runtime.ChangeListGenerator;
import wprebuild.kernel.runtime.ChangePipeline;
import wprebuild.kernel.runtime.GeneratedChanges;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.runtime.ProjectWriteGate;

@DatabaseTest
@TestPropertySource(properties = {"wp.cluster.enabled=true", "wp.cluster.advertised-url=http://127.0.0.1:1"})
class ProjectReadAccessTest {

    private static final UserId USER = UserId.SYSTEM;

    private static final Duration IDLE = Duration.ofMinutes(30);

    private final ProjectReadAccess access;

    private final ProjectRuntimeRegistry registry;

    private final JdbcClient jdbc;

    private final ClusterInstanceId instanceId;

    private final ProjectSearchIndex search;

    private final ProjectEventHub events;

    private final RuntimeProperties properties;

    ProjectReadAccessTest(
            ProjectReadAccess access,
            ProjectRuntimeRegistry registry,
            JdbcClient jdbc,
            ClusterInstanceId instanceId,
            ProjectSearchIndex search,
            ProjectEventHub events,
            RuntimeProperties properties) {
        this.access = access;
        this.registry = registry;
        this.jdbc = jdbc;
        this.instanceId = instanceId;
        this.search = search;
        this.events = events;
        this.properties = properties;
    }

    @Test
    void uses_default_detached_cache_limits() {
        assertThat(properties.detachedMax()).isEqualTo(2);
        assertThat(properties.detachedIdle()).isEqualTo(Duration.ofMinutes(2));
        assertThatThrownBy(() -> new RuntimeProperties(IDLE, 20, 500, 0, Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RuntimeProperties(IDLE, 20, 500, 2, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void held_project_uses_the_registry_handle() {
        Fixture fixture = Fixture.clustered();
        ProjectId projectId = ProjectId.random();
        ProjectHandle owned = handle(3);
        when(fixture.registry.peek(projectId)).thenReturn(Optional.of(owned));

        ProjectHandle used = fixture.access.readAtLeast(projectId, 3, h -> h);

        assertThat(used).isSameAs(owned);
        verify(fixture.factory, never()).createDetached(any());
        verify(fixture.registry, never()).get(any());
        assertThat(fixture.meters.get("wp.runtime.detached.load").timer().count())
                .isZero();
    }

    @Test
    void single_instance_falls_back_to_registry_get() {
        Fixture fixture = Fixture.singleInstance();
        ProjectId projectId = ProjectId.random();
        ProjectHandle owned = handle(1);
        when(fixture.registry.get(projectId)).thenReturn(owned);
        when(fixture.registry.peek(projectId)).thenReturn(Optional.empty());

        ProjectHandle used = fixture.access.readAtLeast(projectId, 1, h -> h);

        assertThat(used).isSameAs(owned);
        verify(fixture.registry).get(projectId);
        verify(fixture.factory, never()).createDetached(any());
    }

    @Test
    void unheld_project_creates_a_detached_runtime_without_a_lease() {
        ProjectId projectId = ProjectId.random();
        new TestData(jdbc).insertProject(projectId, USER);
        assertThat(registry.peek(projectId)).isEmpty();

        long head = access.readAtLeast(
                projectId, 0, handle -> handle.runtime().head().value());

        assertThat(head).isZero();
        assertThat(registry.peek(projectId)).isEmpty();
        Integer leases = jdbc.sql("""
                        select count(*) from project_leases
                         where project_id = ? and instance_id = ?
                        """)
                .param(projectId.value())
                .param(instanceId.value())
                .query(Integer.class)
                .single();
        assertThat(leases).isZero();
    }

    @Test
    void detached_runtime_reloads_once_when_behind() {
        Fixture fixture = Fixture.clustered();
        ProjectId projectId = ProjectId.random();
        AtomicLong head = new AtomicLong(0);
        when(fixture.registry.peek(projectId)).thenReturn(Optional.empty());
        when(fixture.factory.createDetached(projectId)).thenAnswer(invocation -> handle(head.get()));

        assertThatThrownBy(() -> fixture.access.readAtLeast(projectId, 4, h -> h))
                .isInstanceOf(OutboxRetryLater.class);
        assertThat(fixture.meters.get("wp.runtime.detached.reload").counter().count())
                .isEqualTo(1);
        assertThat(fixture.meters
                        .get("wp.runtime.detached.retry_later")
                        .counter()
                        .count())
                .isEqualTo(1);
        verify(fixture.factory, times(2)).createDetached(projectId);

        head.set(4);
        long seen = fixture.access.readAtLeast(
                projectId, 4, handle -> handle.runtime().head().value());

        assertThat(seen).isEqualTo(4);
        verify(fixture.factory, times(3)).createDetached(projectId);
        assertThat(fixture.meters.get("wp.runtime.detached.reload").counter().count())
                .isEqualTo(2);
    }

    @Test
    void third_detached_project_evicts_the_earliest() {
        Fixture fixture = Fixture.clustered();
        ProjectId first = ProjectId.random();
        ProjectId second = ProjectId.random();
        ProjectId third = ProjectId.random();
        AtomicInteger loads = new AtomicInteger();
        ProjectHandle firstHandle = handle(0);
        ProjectHandle secondHandle = handle(0);
        ProjectHandle thirdHandle = handle(0);
        ProjectHandle reloaded = handle(0);
        when(fixture.registry.peek(any())).thenReturn(Optional.empty());
        when(fixture.factory.createDetached(any())).thenAnswer(invocation -> {
            loads.incrementAndGet();
            ProjectId id = invocation.getArgument(0);
            if (id.equals(first)) {
                return loads.get() <= 3 ? firstHandle : reloaded;
            }
            if (id.equals(second)) {
                return secondHandle;
            }
            return thirdHandle;
        });

        fixture.access.readAtLeast(first, 0, h -> h);
        fixture.access.readAtLeast(second, 0, h -> h);
        fixture.access.readAtLeast(third, 0, h -> h);
        fixture.access.cleanUpDetached();

        assertThat(loads.get()).isEqualTo(3);
        assertThat(fixture.access.detachedKeys()).containsExactly(second, third);
        fixture.access.readAtLeast(first, 0, h -> h);
        assertThat(loads.get()).isEqualTo(4);
    }

    @Test
    void retired_detached_handle_reloads_instead_of_failing() {
        Fixture fixture = Fixture.clustered();
        ProjectId projectId = ProjectId.random();
        ProjectHandle first = handle(3);
        ProjectHandle replacement = handle(3);
        when(fixture.registry.peek(projectId)).thenReturn(Optional.empty());
        when(fixture.factory.createDetached(projectId)).thenReturn(first, replacement);

        ProjectHandle loaded = fixture.access.readAtLeast(projectId, 3, h -> h);
        assertThat(loaded).isSameAs(first);
        first.runtime().markCorrupted();

        ProjectHandle used = fixture.access.readAtLeast(projectId, 3, h -> h);

        assertThat(used).isSameAs(replacement);
        verify(fixture.factory, times(2)).createDetached(projectId);
    }

    @Test
    void createDetached_does_not_register_listeners() {
        List<RevisionCommittedEvent> published = new ArrayList<>();
        ProjectRuntimeFactory runtimeFactory = realFactory(published);

        ProjectHandle detached = runtimeFactory.createDetached(ProjectId.random());
        detached.pipeline().apply(USER, declare());
        assertThat(published).isEmpty();
        assertThat(detached.runtime().head().value()).isEqualTo(1);

        ProjectId ownedId = ProjectId.random();
        ProjectHandle owned = runtimeFactory.create(ownedId);
        owned.pipeline().apply(USER, declare());
        assertThat(published).extracting(RevisionCommittedEvent::projectId).containsExactly(ownedId);
    }

    @Test
    void detached_load_does_not_touch_search_index_or_event_ring() throws Exception {
        ProjectId projectId = ProjectId.random();
        new TestData(jdbc).insertProject(projectId, USER);
        long indexedBefore = search.indexedRevision(projectId);
        int ringBefore = ringSize(projectId);

        access.readAtLeast(projectId, 0, handle -> handle.runtime().head().value());

        assertThat(search.indexedRevision(projectId)).isEqualTo(indexedBefore).isEqualTo(-1);
        assertThat(ringSize(projectId)).isEqualTo(ringBefore).isZero();
        assertThat(registry.peek(projectId)).isEmpty();
    }

    @Test
    void consecutive_retry_later_logs_a_warning_at_the_threshold() {
        Fixture fixture = Fixture.clustered();
        ProjectId projectId = ProjectId.random();
        when(fixture.registry.peek(projectId)).thenReturn(Optional.empty());
        ProjectHandle lagging = handle(0);
        when(fixture.factory.createDetached(projectId)).thenReturn(lagging);
        ListAppender<ILoggingEvent> appender = attachLog(ProjectReadAccess.class);

        for (int i = 0; i < 9; i++) {
            assertThatThrownBy(() -> fixture.access.readAtLeast(projectId, 2, h -> h))
                    .isInstanceOf(OutboxRetryLater.class);
        }
        assertThat(appender.list.stream().filter(event -> event.getLevel() == Level.WARN))
                .isEmpty();

        assertThatThrownBy(() -> fixture.access.readAtLeast(projectId, 2, h -> h))
                .isInstanceOf(OutboxRetryLater.class);

        assertThat(appender.list.stream()
                        .filter(event -> event.getLevel() == Level.WARN)
                        .map(ILoggingEvent::getFormattedMessage))
                .anyMatch(message ->
                        message.contains(projectId.toString()) && message.contains("2") && message.contains("0"));
    }

    private int ringSize(ProjectId projectId) throws Exception {
        Field windows = ProjectEventHub.class.getDeclaredField("windows");
        windows.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<ProjectId, ?> map = (Map<ProjectId, ?>) windows.get(events);
        Object window = map.get(projectId);
        if (window == null) {
            return 0;
        }
        Field slotsField = window.getClass().getDeclaredField("slots");
        slotsField.setAccessible(true);
        return ((java.util.Collection<?>) slotsField.get(window)).size();
    }

    private static ListAppender<ILoggingEvent> attachLog(Class<?> type) {
        Logger logger = (Logger) LoggerFactory.getLogger(type);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private static ProjectHandle handle(long head) {
        ProjectRuntime runtime = mock(ProjectRuntime.class);
        AtomicBoolean corrupted = new AtomicBoolean();
        lenient().when(runtime.isCorrupted()).thenAnswer(invocation -> corrupted.get());
        lenient()
                .doAnswer(invocation -> {
                    corrupted.set(true);
                    return null;
                })
                .when(runtime)
                .markCorrupted();
        lenient()
                .doReturn(head == 0 ? RevisionNumber.ZERO : RevisionNumber.of(head))
                .when(runtime)
                .head();
        return new ProjectHandle(runtime, new ProjectWriteGate(), mock(ChangePipeline.class));
    }

    private static ProjectRuntimeFactory realFactory(List<RevisionCommittedEvent> published) {
        AccessService accessService = mock(AccessService.class);
        lenient()
                .when(accessService.can(any(UserId.class), any(ProjectId.class), any()))
                .thenReturn(true);
        return new ProjectRuntimeFactory(
                new InMemoryRevisionLog(),
                new InMemorySnapshotStore(),
                new OfnZipSnapshotCodec(),
                new DefaultProjectSettingsProvider(),
                accessService,
                collecting(published),
                Runnable::run,
                RuntimeProperties.of(IDLE, 20, 500));
    }

    private static ApplicationEventPublisher collecting(List<RevisionCommittedEvent> events) {
        return new ApplicationEventPublisher() {
            @Override
            public void publishEvent(ApplicationEvent event) {
                publishEvent((Object) event);
            }

            @Override
            public void publishEvent(Object event) {
                if (event instanceof RevisionCommittedEvent committed) {
                    events.add(committed);
                }
            }
        };
    }

    private static ChangeListGenerator<String> declare() {
        return new ChangeListGenerator<>() {
            @Override
            public GeneratedChanges<String> generate(ChangeContext context) {
                OntologyChange change = new DeclareOntology(OntologyKey.of(1), Optional.empty(), Optional.empty());
                return new GeneratedChanges<>(List.of(change), "ok");
            }
        };
    }

    private static final class Fixture {

        private final ProjectRuntimeRegistry registry = mock(ProjectRuntimeRegistry.class);

        private final ProjectRuntimeFactory factory = mock(ProjectRuntimeFactory.class);

        private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

        private final ProjectReadAccess access;

        private Fixture(boolean cluster) {
            this.access = new ProjectReadAccess(
                    registry,
                    factory,
                    new RuntimeProperties(IDLE, 20, 500, 2, Duration.ofMinutes(2)),
                    Ticker.systemTicker(),
                    meters,
                    cluster ? clusterOn() : clusterOff());
        }

        private static Fixture clustered() {
            return new Fixture(true);
        }

        private static Fixture singleInstance() {
            return new Fixture(false);
        }
    }

    private static ClusterProperties clusterOff() {
        return new ClusterProperties(
                false,
                null,
                Duration.ofSeconds(30),
                Duration.ofSeconds(10),
                Duration.ofSeconds(5),
                Duration.ofSeconds(5),
                Duration.ofSeconds(2),
                Duration.ofSeconds(120),
                Duration.ofSeconds(60));
    }

    private static ClusterProperties clusterOn() {
        return new ClusterProperties(
                true,
                "http://127.0.0.1:1",
                Duration.ofSeconds(30),
                Duration.ofSeconds(10),
                Duration.ofSeconds(5),
                Duration.ofSeconds(5),
                Duration.ofSeconds(2),
                Duration.ofSeconds(120),
                Duration.ofSeconds(60));
    }
}
