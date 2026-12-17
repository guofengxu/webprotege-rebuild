package wprebuild.kernel.mansyntax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.DATA;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.ENGLISH;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.FIRST;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.SECOND;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.cls;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.declaration;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.label;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotationAssertionAxiom;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDeclarationAxiom;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;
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
import wprebuild.kernel.iri.CreatePermissionDeniedException;
import wprebuild.kernel.iri.DefaultFreshIriMinter;
import wprebuild.kernel.iri.FreshEntityIri;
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
 * BS-27. Manchester Frame edits become axiom changes through {@link ChangePipeline}.
 */
class BS27_ManchesterFrameChangeGeneratorTest {

    private static final Instant TIMESTAMP = Instant.parse("2026-12-14T00:00:00Z");

    private static final Clock CLOCK = Clock.fixed(TIMESTAMP, ZoneOffset.UTC);

    private static final UserId USER = new UserId("editor");

    private static final String PREFIX = "http://example.org/";

    private static final OWLClass TRAY = cls("Tray");

    private static final OWLClass BIN = cls("Bin");

    private static final OWLClass CRATE = cls("Crate");

    @Test
    void adds_one_axiom_and_removes_one_axiom() {
        Session session = Session.open();
        session.seedTrayWithParents(BIN, CRATE);
        String from = session.render(TRAY);
        String to = from.replace("Bin", "owl:Thing");

        ChangeApplicationResult<OWLEntity> result = session.apply(edit(from, to));

        assertThat(result.revision()).isPresent();
        assertThat(session.runtime.ontologies().containsAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, BIN)))
                .isFalse();
        assertThat(session.runtime
                        .ontologies()
                        .containsAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, DATA.getOWLThing())))
                .isTrue();
        assertThat(session.runtime.ontologies().containsAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, CRATE)))
                .isTrue();
        assertThat(result.effectiveChanges())
                .anyMatch(change -> change instanceof RemoveAxiom remove
                        && remove.owlAxiom() instanceof OWLSubClassOfAxiom sub
                        && sub.getSuperClass().equals(BIN));
        assertThat(result.effectiveChanges())
                .anyMatch(change -> change instanceof AddAxiom add
                        && add.owlAxiom() instanceof OWLSubClassOfAxiom sub
                        && sub.getSuperClass().equals(DATA.getOWLThing()));
    }

    @Test
    void removes_the_same_axiom_from_every_ontology_that_contains_it() {
        Session session = Session.open();
        OWLAxiom subclass = DATA.getOWLSubClassOfAxiom(TRAY, BIN);
        session.seed(List.of(
                new DeclareOntology(FIRST, Optional.empty(), Optional.empty()),
                new DeclareOntology(SECOND, Optional.empty(), Optional.empty()),
                new AddAxiom(FIRST, declaration(TRAY)),
                new AddAxiom(FIRST, label(TRAY, "Tray")),
                new AddAxiom(FIRST, declaration(BIN)),
                new AddAxiom(FIRST, label(BIN, "Bin")),
                new AddAxiom(FIRST, subclass),
                new AddAxiom(SECOND, subclass)));
        String from = session.render(TRAY);
        String to = from.replace("Bin", "owl:Thing");

        session.apply(edit(from, to));

        assertThat(session.runtime.ontologies().containsAxiom(FIRST, subclass)).isFalse();
        assertThat(session.runtime.ontologies().containsAxiom(SECOND, subclass)).isFalse();
    }

    @Test
    void unchanged_save_does_not_write_a_revision() {
        Session session = Session.open();
        session.seedTrayWithComment("stackable");
        String from = session.render(TRAY);

        ChangeApplicationResult<OWLEntity> result = session.apply(edit(from, from));

        assertThat(from).contains("Annotations:");
        assertThat(result.revision()).isEmpty();
        assertThat(session.runtime.head()).isEqualTo(RevisionNumber.of(1));
        assertThat(session.log.get(session.projectId, RevisionNumber.of(2))).isEmpty();
    }

    @Test
    void revision_description_includes_the_commit_message() {
        Session session = Session.open();
        session.seedTrayWithParents(BIN);
        String from = session.render(TRAY);
        String to = from.replace("Bin", "owl:Thing");

        ChangeApplicationResult<OWLEntity> result = session.apply(
                new ManchesterFrameEdit(TRAY, from, to, List.of(), Optional.of("clarified the parent"), "en"));

        assertThat(result.revision().orElseThrow().description())
                .isEqualTo("Edited description of Tray.\nclarified the parent");
    }

    @Test
    void foreign_axioms_are_rejected_without_writing_a_revision() {
        Session session = Session.open();
        session.seedTrayWithParents(BIN);
        String from = session.render(TRAY);
        String to = from + "\nClass: Bin\nSubClassOf: owl:Thing\n";
        RevisionNumber head = session.runtime.head();
        long axioms = session.runtime.ontologies().axiomCount();

        assertThatThrownBy(() -> session.apply(edit(from, to)))
                .isInstanceOf(ManchesterForeignAxiomException.class)
                .satisfies(error -> {
                    ManchesterForeignAxiomException foreign = (ManchesterForeignAxiomException) error;
                    assertThat(foreign.axiom()).isNotNull();
                    assertThat(foreign.renderedText()).isNotBlank();
                    assertThat(foreign.code()).isEqualTo("MANCHESTER_FOREIGN_AXIOM");
                });

        assertThat(session.runtime.head()).isEqualTo(head);
        assertThat(session.runtime.ontologies().axiomCount()).isEqualTo(axioms);
        assertThat(session.log.get(session.projectId, head.next())).isEmpty();
    }

    @Test
    void fresh_entities_are_minted_with_a_declaration_and_label() {
        Session session = Session.open();
        session.seedTrayWithParents(BIN);
        String from = session.render(TRAY);
        String to = from.replace("Bin", "Pallet");

        ChangeApplicationResult<OWLEntity> result = session.apply(new ManchesterFrameEdit(
                TRAY, from, to, List.of(new FreshEntityRequest("Pallet", EntityType.CLASS)), Optional.empty(), "en"));

        assertThat(result.revision()).isPresent();
        assertThat(result.renameMap()).isNotEmpty();
        IRI minted = result.renameMap().values().iterator().next();
        OWLClass created = DATA.getOWLClass(minted);
        assertThat(FreshEntityIri.isFresh(minted)).isFalse();
        assertThat(session.runtime.ontologies().containsEntity(created)).isTrue();
        assertThat(session.runtime.ontologies().containsAxiom(FIRST, DATA.getOWLDeclarationAxiom(created)))
                .isTrue();
        assertThat(session.runtime.ontologies().annotationAssertions(minted))
                .anyMatch(axiom -> axiom.getProperty().isLabel()
                        && axiom.getValue()
                                .asLiteral()
                                .orElseThrow()
                                .getLiteral()
                                .equals("Pallet"));
        assertThat(session.runtime.ontologies().containsAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, created)))
                .isTrue();
        assertThat(result.effectiveChanges())
                .allSatisfy(change -> change.signature()
                        .forEach(entity -> assertThat(FreshEntityIri.isFresh(entity.getIRI()))
                                .isFalse()));
        assertThat(axioms(result, OWLDeclarationAxiom.class)).isNotEmpty();
        assertThat(axioms(result, OWLAnnotationAssertionAxiom.class)).isNotEmpty();
    }

    @Test
    void create_permission_denied_does_not_write_a_revision() {
        Session session = Session.open((user, type) -> false);
        session.seedTrayWithParents(BIN);
        String from = session.render(TRAY);
        String to = from.replace("Bin", "Pallet");
        RevisionNumber head = session.runtime.head();

        assertThatThrownBy(() -> session.apply(new ManchesterFrameEdit(
                        TRAY,
                        from,
                        to,
                        List.of(new FreshEntityRequest("Pallet", EntityType.CLASS)),
                        Optional.empty(),
                        "en")))
                .isInstanceOf(CreatePermissionDeniedException.class);

        assertThat(session.runtime.head()).isEqualTo(head);
        assertThat(session.log.get(session.projectId, head.next())).isEmpty();
        assertThat(session.runtime.ontologies().signature())
                .noneMatch(entity -> FreshEntityIri.isFresh(entity.getIRI()));
    }

    @Test
    void rejects_oversized_from_to_or_message_and_duplicate_fresh_names() {
        String huge = "x".repeat(200_001);
        assertThatThrownBy(
                        () -> new ManchesterFrameEdit(TRAY, huge, "Class: Tray\n", List.of(), Optional.empty(), "en"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () -> new ManchesterFrameEdit(TRAY, "Class: Tray\n", huge, List.of(), Optional.empty(), "en"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ManchesterFrameEdit(
                        TRAY, "Class: Tray\n", "Class: Tray\n", List.of(), Optional.of("m".repeat(1001)), "en"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ManchesterFrameEdit(
                        TRAY,
                        "Class: Tray\n",
                        "Class: Tray\n",
                        List.of(
                                new FreshEntityRequest("Pallet", EntityType.CLASS),
                                new FreshEntityRequest("Pallet", EntityType.OBJECT_PROPERTY)),
                        Optional.empty(),
                        "en"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Pallet");
    }

    private static ManchesterFrameEdit edit(String from, String to) {
        return new ManchesterFrameEdit(TRAY, from, to, List.of(), Optional.empty(), "en");
    }

    private static <T extends OWLAxiom> List<T> axioms(ChangeApplicationResult<?> result, Class<T> type) {
        return result.effectiveChanges().stream()
                .map(OntologyChange::axiom)
                .flatMap(Optional::stream)
                .filter(type::isInstance)
                .map(type::cast)
                .toList();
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
            return open(CreatePermission.ALLOW_ALL);
        }

        private static Session open(CreatePermission permission) {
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
                    new DefaultFreshIriMinter(creator, permission),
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

        private void seedTrayWithParents(OWLClass... parents) {
            List<OntologyChange> changes = new ArrayList<>();
            changes.add(new DeclareOntology(FIRST, Optional.empty(), Optional.empty()));
            changes.add(new AddAxiom(FIRST, declaration(TRAY)));
            changes.add(new AddAxiom(FIRST, label(TRAY, "Tray")));
            for (OWLClass parent : parents) {
                changes.add(new AddAxiom(FIRST, declaration(parent)));
                changes.add(new AddAxiom(
                        FIRST, label(parent, parent.getIRI().getIRIString().substring(PREFIX.length()))));
                changes.add(new AddAxiom(FIRST, DATA.getOWLSubClassOfAxiom(TRAY, parent)));
            }
            seed(changes);
        }

        private void seedTrayWithComment(String comment) {
            seed(List.of(
                    new DeclareOntology(FIRST, Optional.empty(), Optional.empty()),
                    new AddAxiom(FIRST, declaration(TRAY)),
                    new AddAxiom(FIRST, label(TRAY, "Tray")),
                    new AddAxiom(
                            FIRST,
                            DATA.getOWLAnnotationAssertionAxiom(
                                    DATA.getRDFSComment(), TRAY.getIRI(), DATA.getOWLLiteral(comment)))));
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
