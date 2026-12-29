package wprebuild.app.watch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLEntity;
import wprebuild.app.access.AccessService;
import wprebuild.app.access.Action;
import wprebuild.app.access.UserAccount;
import wprebuild.app.access.UserService;
import wprebuild.app.bus.ProjectExistenceCheck;
import wprebuild.app.bus.ProjectExistenceCheck.ProjectState;
import wprebuild.app.integration.MailDeliveryRepository;
import wprebuild.app.integration.MailEnqueue;
import wprebuild.app.integration.MailProperties;
import wprebuild.app.ontology.ProjectHandle;
import wprebuild.app.ontology.ProjectReadAccess;
import wprebuild.app.project.ProjectDetails;
import wprebuild.app.project.ProjectRepository;
import wprebuild.app.revision.OutboxMessage;
import wprebuild.app.revision.OutboxRetryLater;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.ontology.OwlApiProjectOntologies;
import wprebuild.kernel.revision.Revision;
import wprebuild.kernel.revision.RevisionLog;
import wprebuild.kernel.runtime.ChangePipeline;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.runtime.ProjectWriteGate;
import wprebuild.kernel.shortform.DisplayNameView;

/** BS-22: watch-mail outbox consumer (P6-88). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WatchNotificationOutboxConsumerTest {

    private static final Instant TS = Instant.parse("2026-01-15T12:00:00Z");

    private static final ProjectId PROJECT = ProjectId.of("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");

    private static final UserId AUTHOR = new UserId("author");

    private static final UserId WATCHER = new UserId("watcher");

    private static final UserId OTHER = new UserId("other");

    private static final OntologyKey ONTOLOGY = OntologyKey.of(1);

    private static final OWLDataFactory DATA = OWLManager.getOWLDataFactory();

    private static final OWLClass CLASS_A = DATA.getOWLClass(IRI.create("http://example.org/A"));

    private static final OWLClass CLASS_B = DATA.getOWLClass(IRI.create("http://example.org/B"));

    @Mock
    private WatchRepository watchRepository;

    @Mock
    private WatchMatcher matcher;

    @Mock
    private RevisionLog revisionLog;

    @Mock
    private ProjectReadAccess readAccess;

    @Mock
    private AccessService access;

    @Mock
    private UserService users;

    @Mock
    private ProjectRepository projects;

    @Mock
    private ProjectExistenceCheck existence;

    @Mock
    private MailDeliveryRepository deliveries;

    @Mock
    private ProjectRuntime runtime;

    @Mock
    private ChangePipeline pipeline;

    @Mock
    private DisplayNameView displayNames;

    private final ProjectWriteGate gate = new ProjectWriteGate();

    @BeforeEach
    void commonStubs() {
        when(existence.state(PROJECT)).thenReturn(ProjectState.ACTIVE);
        when(readAccess.readAtLeast(eq(PROJECT), anyLong(), any())).thenAnswer(invocation -> {
            long minRevision = invocation.getArgument(1);
            Function<ProjectHandle, ?> reader = invocation.getArgument(2);
            ProjectHandle handle = new ProjectHandle(runtime, gate, pipeline);
            return gate.read(() -> {
                if (runtime.head().value() < minRevision) {
                    throw new OutboxRetryLater("watch-mail waiting for runtime head "
                            + runtime.head().value()
                            + " to reach "
                            + minRevision);
                }
                return reader.apply(handle);
            });
        });
        when(runtime.isCorrupted()).thenReturn(false);
        when(runtime.head()).thenReturn(RevisionNumber.of(1));
        when(runtime.view(DisplayNameView.class)).thenReturn(displayNames);
        when(runtime.ontologies()).thenReturn(OwlApiProjectOntologies.empty());
        when(displayNames.displayName(any(OWLEntity.class))).thenAnswer(invocation -> {
            OWLEntity entity = invocation.getArgument(0);
            return entity.getIRI().getFragment();
        });
        when(watchRepository.listByProject(PROJECT)).thenReturn(List.of(watch(WATCHER, CLASS_A, WatchType.ENTITY)));
        when(revisionLog.read(eq(PROJECT), any(), any()))
                .thenAnswer(invocation -> Stream.of(revision(1, AUTHOR, List.of(declaration(CLASS_A)))));
        when(matcher.match(anyList(), anyList(), eq(runtime), anyBoolean()))
                .thenReturn(Map.of(WATCHER, List.of(CLASS_A)));
        when(access.can(WATCHER, PROJECT, Action.VIEW_PROJECT)).thenReturn(true);
        when(users.findById(WATCHER)).thenReturn(Optional.of(account(WATCHER, "Watcher", "watcher@example.org")));
        when(users.findById(AUTHOR)).thenReturn(Optional.of(account(AUTHOR, "Author", "author@example.org")));
        when(projects.find(PROJECT)).thenReturn(Optional.of(projectDetails("Warehouse")));
        when(deliveries.insert(any(), any(), any(), any(), any())).thenReturn(true);
    }

    @Test
    void author_is_excluded() {
        when(matcher.match(anyList(), anyList(), eq(runtime), anyBoolean()))
                .thenReturn(Map.of(AUTHOR, List.of(CLASS_A), WATCHER, List.of(CLASS_A)));
        when(access.can(AUTHOR, PROJECT, Action.VIEW_PROJECT)).thenReturn(true);

        consumer(true, "https://wp.example").accept(List.of(committed(10, 1)));

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(deliveries).insert(keys.capture(), any(), any(), any(), any());
        assertThat(keys.getAllValues()).containsExactly("watch-mail:10:watcher");
    }

    @Test
    void skips_watcher_without_view_project_or_email() {
        when(matcher.match(anyList(), anyList(), eq(runtime), anyBoolean()))
                .thenReturn(Map.of(WATCHER, List.of(CLASS_A), OTHER, List.of(CLASS_A)));
        when(access.can(WATCHER, PROJECT, Action.VIEW_PROJECT)).thenReturn(false);
        when(access.can(OTHER, PROJECT, Action.VIEW_PROJECT)).thenReturn(true);
        when(users.findById(OTHER)).thenReturn(Optional.of(account(OTHER, "Other", null)));

        consumer(true, null).accept(List.of(committed(11, 1)));

        verify(deliveries, never()).insert(any(), any(), any(), any(), any());
    }

    @Test
    void one_mail_per_user_for_multiple_entities_in_the_same_revision() {
        when(matcher.match(anyList(), anyList(), eq(runtime), anyBoolean()))
                .thenReturn(Map.of(WATCHER, List.of(CLASS_A, CLASS_B)));

        consumer(true, null).accept(List.of(committed(12, 1)));

        ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
        verify(deliveries)
                .insert(eq("watch-mail:12:watcher"), eq("watcher@example.org"), any(), bodies.capture(), any());
        assertThat(bodies.getValue()).contains("A").contains("B");
    }

    @Test
    void lagging_first_message_throws_retry_later() {
        when(runtime.head()).thenReturn(RevisionNumber.of(0));

        assertThatThrownBy(() -> consumer(true, null).accept(List.of(committed(20, 1))))
                .isInstanceOf(OutboxRetryLater.class);
        verify(deliveries, never()).insert(any(), any(), any(), any(), any());
    }

    @Test
    void lagging_later_message_partially_acks_previous() {
        when(runtime.head()).thenReturn(RevisionNumber.of(1));
        when(revisionLog.read(eq(PROJECT), eq(RevisionNumber.of(1)), eq(RevisionNumber.of(1))))
                .thenAnswer(invocation -> Stream.of(revision(1, AUTHOR, List.of(declaration(CLASS_A)))));
        when(revisionLog.read(eq(PROJECT), eq(RevisionNumber.of(2)), eq(RevisionNumber.of(2))))
                .thenAnswer(invocation -> Stream.of(revision(2, AUTHOR, List.of(declaration(CLASS_B)))));

        long ack = consumer(true, null).accept(List.of(committed(30, 1), committed(31, 2)));

        assertThat(ack).isEqualTo(30L);
        verify(deliveries).insert(eq("watch-mail:30:watcher"), any(), any(), any(), any());
        verify(deliveries, never()).insert(eq("watch-mail:31:watcher"), any(), any(), any(), any());
    }

    @Test
    void empty_watches_confirm_without_reading_revision() {
        when(watchRepository.listByProject(PROJECT)).thenReturn(List.of());

        long ack = consumer(true, null).accept(List.of(committed(40, 1)));

        assertThat(ack).isEqualTo(40L);
        verify(revisionLog, never()).read(any(), any(), any());
        verify(deliveries, never()).insert(any(), any(), any(), any(), any());
    }

    @Test
    void mail_disabled_registers_skipped_and_confirms() {
        long ack = consumer(false, null).accept(List.of(committed(50, 1)));

        assertThat(ack).isEqualTo(50L);
        ArgumentCaptor<String> status = ArgumentCaptor.forClass(String.class);
        verify(deliveries)
                .insert(eq("watch-mail:50:watcher"), eq("watcher@example.org"), any(), any(), status.capture());
        assertThat(status.getValue()).isEqualTo("SKIPPED");
    }

    @Test
    void replaying_the_same_batch_uses_the_same_idempotency_key() {
        WatchNotificationOutboxConsumer consumer = consumer(true, null);
        List<OutboxMessage> batch = List.of(committed(60, 1));

        consumer.accept(batch);
        consumer.accept(batch);

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(deliveries, times(2)).insert(keys.capture(), any(), any(), any(), any());
        assertThat(keys.getAllValues()).containsOnly("watch-mail:60:watcher");
    }

    @Test
    void strips_cr_lf_from_subject_and_escapes_html() {
        when(projects.find(PROJECT)).thenReturn(Optional.of(projectDetails("Ware\r\nhouse")));
        when(users.findById(AUTHOR)).thenReturn(Optional.of(account(AUTHOR, "Auth\nor", "author@example.org")));
        when(displayNames.displayName(CLASS_A)).thenReturn("A <script>");

        consumer(true, null).accept(List.of(committed(70, 1)));

        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(deliveries).insert(any(), any(), subject.capture(), body.capture(), any());
        assertThat(subject.getValue()).doesNotContain("\r").doesNotContain("\n");
        assertThat(body.getValue()).contains("A &lt;script&gt;").doesNotContain("<script>");
    }

    @Test
    void encodes_iri_and_escapes_href_attribute() {
        OWLClass awkward = DATA.getOWLClass(IRI.create("http://example.org/A#x&y\"z"));
        when(matcher.match(anyList(), anyList(), eq(runtime), anyBoolean()))
                .thenReturn(Map.of(WATCHER, List.of(awkward)));
        when(displayNames.displayName(awkward)).thenReturn("Awkward");

        consumer(true, "https://wp.example/").accept(List.of(committed(80, 1)));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(deliveries).insert(any(), any(), any(), body.capture(), any());
        assertThat(body.getValue())
                .contains("href=\"https://wp.example/projects/" + PROJECT + "/class?entity=")
                .contains("%23")
                .contains("%26")
                .contains("%22")
                .doesNotContain("entity=http://example.org/A#")
                .doesNotContain("y\"z");
    }

    @Test
    void label_only_revision_is_mailed() {
        OwlApiProjectOntologies ontologies = OwlApiProjectOntologies.empty();
        ontologies.apply(List.of(
                new DeclareOntology(ONTOLOGY, Optional.empty(), Optional.empty()),
                new AddAxiom(ONTOLOGY, DATA.getOWLDeclarationAxiom(CLASS_A))));
        when(runtime.ontologies()).thenReturn(ontologies);
        OntologyChange label = new AddAxiom(
                ONTOLOGY,
                DATA.getOWLAnnotationAssertionAxiom(
                        DATA.getRDFSLabel(), CLASS_A.getIRI(), DATA.getOWLLiteral("Alpha")));
        when(revisionLog.read(eq(PROJECT), any(), any()))
                .thenAnswer(invocation -> Stream.of(revision(1, AUTHOR, List.of(label))));
        ArgumentCaptor<List<OWLEntity>> subjects = ArgumentCaptor.forClass(List.class);
        when(matcher.match(subjects.capture(), anyList(), eq(runtime), anyBoolean()))
                .thenReturn(Map.of(WATCHER, List.of(CLASS_A)));

        consumer(true, null).accept(List.of(committed(90, 1)));

        assertThat(subjects.getValue()).containsExactly(CLASS_A);
        verify(deliveries).insert(eq("watch-mail:90:watcher"), any(), any(), any(), any());
    }

    @Test
    void missing_and_trashed_projects_are_acked() {
        when(existence.state(PROJECT)).thenReturn(ProjectState.MISSING);
        long missing = consumer(true, null).accept(List.of(committed(100, 1)));
        when(existence.state(PROJECT)).thenReturn(ProjectState.TRASHED);
        long trashed = consumer(true, null).accept(List.of(committed(101, 1)));

        assertThat(missing).isEqualTo(100L);
        assertThat(trashed).isEqualTo(101L);
        verify(watchRepository, never()).listByProject(any());
    }

    private WatchNotificationOutboxConsumer consumer(boolean mailEnabled, String linkBaseUrl) {
        MailProperties mailProperties = MailProperties.enqueueOnly(
                mailEnabled, mailEnabled ? "smtp.example.org" : null, "noreply@example.org", linkBaseUrl);
        MailEnqueue enqueue = new MailEnqueue(deliveries, mailProperties);
        return new WatchNotificationOutboxConsumer(
                watchRepository,
                matcher,
                revisionLog,
                readAccess,
                existence,
                projects,
                access,
                users,
                enqueue,
                mailProperties,
                new WatchProperties(5000));
    }

    private static OutboxMessage committed(long id, long revNo) {
        return new OutboxMessage(id, PROJECT, revNo, "REVISION_COMMITTED", "{}", TS);
    }

    private static Revision revision(long revNo, UserId user, List<OntologyChange> changes) {
        return new Revision(RevisionNumber.of(revNo), user, TS, "edit", changes);
    }

    private static OntologyChange declaration(OWLClass cls) {
        return new AddAxiom(ONTOLOGY, DATA.getOWLDeclarationAxiom(cls));
    }

    private static EntityWatch watch(UserId userId, OWLEntity entity, WatchType watchType) {
        return new EntityWatch(
                PROJECT,
                userId,
                entity.getIRI().toString(),
                entity.getEntityType().getName(),
                watchType,
                TS,
                TS);
    }

    private static UserAccount account(UserId userId, String displayName, String email) {
        return new UserAccount(userId, displayName, email, null, List.of(), null);
    }

    private static ProjectDetails projectDetails(String displayName) {
        return new ProjectDetails(PROJECT, displayName, "", AUTHOR, false, TS, AUTHOR, TS, AUTHOR);
    }
}
