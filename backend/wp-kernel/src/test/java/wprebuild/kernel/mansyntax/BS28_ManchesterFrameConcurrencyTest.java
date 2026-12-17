package wprebuild.kernel.mansyntax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import org.semanticweb.owlapi.model.OWLAnnotationAssertionAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLEntity;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.RemoveAxiom;
import wprebuild.kernel.codec.OfnZipSnapshotCodec;
import wprebuild.kernel.crud.KitEntityCreator;
import wprebuild.kernel.crud.NewEntitySettings;
import wprebuild.kernel.crud.PrefixedNameExpander;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.iri.CreatePermission;
import wprebuild.kernel.iri.DefaultFreshIriMinter;
import wprebuild.kernel.revision.InMemoryRevisionLog;
import wprebuild.kernel.revision.InMemorySnapshotStore;
import wprebuild.kernel.runtime.ChangeApplicationResult;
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
 * BS-28. Saving a Manchester Frame checks from under the generation lock before parsing to.
 */
class BS28_ManchesterFrameConcurrencyTest {

    private static final Instant TIMESTAMP = Instant.parse("2026-12-14T00:00:00Z");

    private static final Clock CLOCK = Clock.fixed(TIMESTAMP, ZoneOffset.UTC);

    private static final UserId USER = new UserId("editor");

    private static final String PREFIX = "http://example.org/";

    private static final OWLClass TRAY = cls("Tray");

    private static final OWLClass BIN = cls("Bin");

    private static final OWLClass CRATE = cls("Crate");

    @Test
    void stale_from_axioms_conflict_and_leave_head_unchanged() {
        Session session = Session.open();
        session.seedTrayWithParent(BIN);
        String from = session.render(TRAY);
        session.seed(List.of(new AddAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, CRATE))));
        String to = from.replace("Bin", "owl:Thing");
        RevisionNumber head = session.runtime.head();

        assertThatThrownBy(() -> session.apply(edit(from, to))).isInstanceOf(ManchesterFrameChangedException.class);

        assertThat(session.runtime.head()).isEqualTo(head);
        assertThat(session.runtime.ontologies().containsAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, CRATE)))
                .isTrue();
        assertThat(session.log.get(session.projectId, head.next())).isEmpty();
    }

    @Test
    void a_display_name_change_of_a_referenced_entity_is_not_a_conflict() {
        Session session = Session.open();
        session.seedTrayWithParent(BIN);
        String original = session.render(TRAY);
        session.rename(BIN, "Bin", "Crate");
        String from = original.replace("Bin", "<http://example.org/Bin>");
        String to = session.render(TRAY);

        ChangeApplicationResult<OWLEntity> result = session.apply(edit(from, to));

        assertThat(result.revision()).isEmpty();
        assertThat(session.runtime.ontologies().containsAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, BIN)))
                .isTrue();
    }

    @Test
    void a_rename_that_makes_from_unparseable_is_a_conflict() {
        Session session = Session.open();
        session.seedTrayWithParent(BIN);
        String from = session.render(TRAY);
        session.rename(BIN, "Bin", "Crate");
        RevisionNumber head = session.runtime.head();

        assertThatThrownBy(() -> session.apply(edit(from, from))).isInstanceOf(ManchesterFrameChangedException.class);

        assertThat(session.runtime.head()).isEqualTo(head);
        assertThat(session.log.get(session.projectId, head.next())).isEmpty();
    }

    @Test
    void stale_from_is_reported_before_a_syntax_error_in_to() {
        Session session = Session.open();
        session.seedTrayWithParent(BIN);
        String from = session.render(TRAY);
        session.seed(List.of(new AddAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, CRATE))));

        assertThatThrownBy(() -> session.apply(edit(from, "Class: Tray\nSubClassOf: (((\n")))
                .isInstanceOf(ManchesterFrameChangedException.class)
                .isNotInstanceOf(ManchesterSyntaxException.class);
    }

    @Test
    void a_fresh_entity_with_the_same_name_as_from_does_not_false_conflict() {
        Session session = Session.open();
        session.seedTrayWithParent(BIN);
        String from = session.render(TRAY);
        String to = from.replace("Bin", "Pallet");

        ChangeApplicationResult<OWLEntity> result = session.apply(new ManchesterFrameEdit(
                TRAY,
                from,
                to,
                List.of(
                        new FreshEntityRequest("Bin", EntityType.CLASS),
                        new FreshEntityRequest("Pallet", EntityType.CLASS)),
                Optional.empty(),
                "en"));

        assertThat(result.revision()).isPresent();
        assertThat(session.runtime.ontologies().containsAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, BIN)))
                .isFalse();
    }

    private static ManchesterFrameEdit edit(String from, String to) {
        return new ManchesterFrameEdit(TRAY, from, to, List.of(), Optional.empty(), "en");
    }

    private static final class Session {
        private final ProjectId projectId;
        private final ProjectRuntime runtime;
        private final InMemoryRevisionLog log;
        private final ChangePipeline pipeline;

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

        private ChangeApplicationResult<OWLEntity> apply(ManchesterFrameEdit edit) {
            return pipeline.apply(USER, new ManchesterFrameChangeGenerator(edit, runtime, FIRST));
        }

        private void seedTrayWithParent(OWLClass parent) {
            seed(List.of(
                    new DeclareOntology(FIRST, Optional.empty(), Optional.empty()),
                    new AddAxiom(FIRST, declaration(TRAY)),
                    new AddAxiom(FIRST, label(TRAY, "Tray")),
                    new AddAxiom(FIRST, declaration(parent)),
                    new AddAxiom(
                            FIRST, label(parent, parent.getIRI().getIRIString().substring(PREFIX.length()))),
                    new AddAxiom(FIRST, declaration(CRATE)),
                    new AddAxiom(FIRST, label(CRATE, "Crate")),
                    new AddAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, parent))));
        }

        private void rename(OWLClass entity, String fromLabel, String toLabel) {
            OWLAnnotationAssertionAxiom oldLabel = label(entity, fromLabel);
            seed(List.of(new RemoveAxiom(FIRST, oldLabel), new AddAxiom(FIRST, label(entity, toLabel))));
        }

        private void seed(List<OntologyChange> changes) {
            pipeline.apply(USER, new ChangeListGenerator<String>() {
                @Override
                public GeneratedChanges<String> generate(ChangeContext ignored) {
                    return new GeneratedChanges<>(changes, "ok");
                }

                @Override
                public String describe(GeneratedChanges<String> generated, List<OntologyChange> effective) {
                    return "seed";
                }
            });
        }
    }
}
