package wprebuild.kernel.mansyntax;

import static org.assertj.core.api.Assertions.assertThat;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.DATA;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.ENGLISH;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.FIRST;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.cls;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.declaration;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.label;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLEntity;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.codec.OfnZipSnapshotCodec;
import wprebuild.kernel.crud.KitEntityCreator;
import wprebuild.kernel.crud.NewEntitySettings;
import wprebuild.kernel.crud.PrefixedNameExpander;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.iri.CreatePermission;
import wprebuild.kernel.iri.DefaultFreshIriMinter;
import wprebuild.kernel.iri.FreshEntityIri;
import wprebuild.kernel.mansyntax.ManchesterFrameCheck.CheckOutcome;
import wprebuild.kernel.revision.InMemoryRevisionLog;
import wprebuild.kernel.revision.InMemorySnapshotStore;
import wprebuild.kernel.runtime.ChangeContext;
import wprebuild.kernel.runtime.ChangeListGenerator;
import wprebuild.kernel.runtime.ChangePipeline;
import wprebuild.kernel.runtime.DerivedView;
import wprebuild.kernel.runtime.GeneratedChanges;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.runtime.ProjectRuntimeLoader;
import wprebuild.kernel.runtime.ProjectWriteGate;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * BS-27. Manchester Frame check uses the server Frame, does not write a revision, and does not mint.
 */
class BS27_ManchesterFrameCheckTest {

    private static final Instant TIMESTAMP = Instant.parse("2026-12-14T00:00:00Z");

    private static final Clock CLOCK = Clock.fixed(TIMESTAMP, ZoneOffset.UTC);

    private static final UserId USER = new UserId("editor");

    private static final String PREFIX = "http://example.org/";

    private static final OWLClass TRAY = cls("Tray");

    private static final OWLClass BIN = cls("Bin");

    @Test
    void reports_unchanged_when_to_matches_the_current_frame() {
        Session session = Session.open();
        session.seedTrayWithParent();
        String to = session.render(TRAY);

        CheckOutcome outcome = session.check(to, List.of());

        assertThat(outcome.status()).isEqualTo(CheckOutcome.Status.UNCHANGED);
        assertThat(outcome.error()).isEmpty();
        assertThat(outcome.foreignAxiom()).isEmpty();
    }

    @Test
    void reports_changed_against_the_server_frame_not_a_stale_empty_pristine() {
        Session session = Session.open();
        session.seedTrayWithParent();
        String empty = "Class: Tray\n";

        CheckOutcome outcome = session.check(empty, List.of());

        assertThat(outcome.status()).isEqualTo(CheckOutcome.Status.CHANGED);
        assertThat(outcome.error()).isEmpty();
        assertThat(outcome.foreignAxiom()).isEmpty();
    }

    @Test
    void reports_syntax_error_without_a_foreign_axiom() {
        Session session = Session.open();
        session.seedTrayWithParent();

        CheckOutcome outcome = session.check("Class: Tray\nSubClassOf: NotAThing\n", List.of());

        assertThat(outcome.status()).isEqualTo(CheckOutcome.Status.ERROR);
        assertThat(outcome.error()).isPresent();
        assertThat(outcome.foreignAxiom()).isEmpty();
        assertThat(outcome.error().orElseThrow().message()).isNotBlank();
    }

    @Test
    void reports_foreign_axiom_without_a_syntax_error() {
        Session session = Session.open();
        session.seedTrayWithParent();
        String to = session.render(TRAY) + "\nClass: Bin\nSubClassOf: owl:Thing\n";

        CheckOutcome outcome = session.check(to, List.of());

        assertThat(outcome.status()).isEqualTo(CheckOutcome.Status.ERROR);
        assertThat(outcome.error()).isEmpty();
        assertThat(outcome.foreignAxiom()).isPresent();
        assertThat(outcome.foreignAxiom().orElseThrow()).isNotBlank();
    }

    @Test
    void check_does_not_write_a_revision_or_mint_fresh_iris() {
        Session session = Session.open();
        session.seedTrayWithParent();
        RevisionNumber head = session.runtime.head();
        long axioms = session.runtime.ontologies().axiomCount();
        String to = session.render(TRAY).replace("Bin", "Pallet");

        CheckOutcome outcome = session.check(to, List.of(new FreshEntityRequest("Pallet", EntityType.CLASS)));

        assertThat(outcome.status()).isEqualTo(CheckOutcome.Status.CHANGED);
        assertThat(session.runtime.head()).isEqualTo(head);
        assertThat(session.runtime.ontologies().axiomCount()).isEqualTo(axioms);
        assertThat(session.log.get(session.projectId, head.next())).isEmpty();
        assertThat(session.runtime.ontologies().signature())
                .noneMatch(entity -> FreshEntityIri.isFresh(entity.getIRI()));
        assertThat(session.runtime.ontologies().signature())
                .noneMatch(entity -> entity.getIRI().getIRIString().contains("Pallet"));
    }

    private static final class Session {
        private final ProjectId projectId;
        private final ProjectRuntime runtime;
        private final InMemoryRevisionLog log;
        private final ChangePipeline pipeline;
        private final ManchesterFrameCheck checker = new ManchesterFrameCheck();

        private Session(ProjectId projectId, ProjectRuntime runtime, InMemoryRevisionLog log, ChangePipeline pipeline) {
            this.projectId = projectId;
            this.runtime = runtime;
            this.log = log;
            this.pipeline = pipeline;
        }

        private static Session open() {
            ProjectId projectId = ProjectId.random();
            InMemoryRevisionLog log = new InMemoryRevisionLog();
            ProjectRuntime runtime = new ProjectRuntimeLoader(
                            log,
                            new InMemorySnapshotStore(),
                            new OfnZipSnapshotCodec(),
                            List.<Supplier<DerivedView>>of(() -> new DisplayNameView(ENGLISH)))
                    .load(projectId);
            KitEntityCreator creator = new KitEntityCreator(
                    () -> NewEntitySettings.defaults(PREFIX, FIRST), () -> new PrefixedNameExpander(Map.of()));
            ChangePipeline pipeline = new ChangePipeline(
                    runtime,
                    new ProjectWriteGate(),
                    log,
                    new DefaultFreshIriMinter(creator, CreatePermission.ALLOW_ALL),
                    List.of(),
                    CLOCK);
            return new Session(projectId, runtime, log, pipeline);
        }

        private DisplayNameView names() {
            return runtime.view(DisplayNameView.class);
        }

        private String render(OWLEntity subject) {
            return new ManchesterFrameRenderer()
                    .render(runtime.ontologies(), names(), subject)
                    .text();
        }

        private CheckOutcome check(String to, List<FreshEntityRequest> fresh) {
            return checker.check(runtime.ontologies(), names(), TRAY, to, fresh, "en");
        }

        private void seedTrayWithParent() {
            pipeline.apply(USER, new ChangeListGenerator<String>() {
                @Override
                public GeneratedChanges<String> generate(ChangeContext ignored) {
                    return new GeneratedChanges<>(
                            List.of(
                                    new DeclareOntology(FIRST, Optional.empty(), Optional.empty()),
                                    new AddAxiom(FIRST, declaration(TRAY)),
                                    new AddAxiom(FIRST, label(TRAY, "Tray")),
                                    new AddAxiom(FIRST, declaration(BIN)),
                                    new AddAxiom(FIRST, label(BIN, "Bin")),
                                    new AddAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, BIN))),
                            "ok");
                }

                @Override
                public String describe(GeneratedChanges<String> generated, List<OntologyChange> effective) {
                    return "seed";
                }
            });
        }
    }
}
