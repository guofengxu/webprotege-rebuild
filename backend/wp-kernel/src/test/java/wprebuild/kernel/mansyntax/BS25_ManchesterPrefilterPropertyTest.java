package wprebuild.kernel.mansyntax;

import static org.assertj.core.api.Assertions.assertThat;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.DATA;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.add;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.cls;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.commentAnnotation;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.declaration;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.emptyProject;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.label;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.names;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.manchestersyntax.renderer.ManchesterOWLSyntaxFrameRenderer;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotation;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;
import org.semanticweb.owlapi.util.ShortFormProvider;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.ontology.MutableProjectOntologies;
import wprebuild.kernel.ontology.ProjectOntologies;

/**
 * BS-25. Pre-filtering keeps {@code writeFrame} equal to copying every candidate axiom.
 */
class BS25_ManchesterPrefilterPropertyTest {

    private static final OWLClass SUBJECT = cls("Subject");

    private static final OWLClass A = cls("A");

    private static final OWLClass B = cls("B");

    private static final OWLClass C = cls("C");

    private static final OWLObjectProperty PART = DATA.getOWLObjectProperty(IRI.create("http://example.org/part"));

    private static final List<OWLAxiom> POOL = pool();

    private final ManchesterFrameRenderer renderer = new ManchesterFrameRenderer();

    @Property(tries = 200)
    void prefiltered_write_frame_matches_copying_every_candidate(@ForAll("axioms") List<OWLAxiom> selected) {
        MutableProjectOntologies ontologies = emptyProject();
        List<OntologyChange> changes = new ArrayList<>();
        changes.add(add(declaration(SUBJECT)));
        changes.add(add(label(SUBJECT, "Subject")));
        for (OWLAxiom axiom : selected) {
            changes.add(add(axiom));
        }
        ontologies.apply(changes);

        Set<OWLAxiom> prefiltered =
                renderer.render(ontologies, names(ontologies), SUBJECT).axioms();
        Set<OWLAxiom> copiedAll = writeFrame(allCandidates(ontologies, SUBJECT));

        assertThat(prefiltered).isEqualTo(copiedAll);
    }

    @Provide
    Arbitrary<List<OWLAxiom>> axioms() {
        return Arbitraries.of(POOL.toArray(OWLAxiom[]::new))
                .list()
                .ofMaxSize(POOL.size())
                .uniqueElements();
    }

    private static List<OWLAxiom> pool() {
        OWLAnnotation note = commentAnnotation("annotated");
        List<OWLAxiom> axioms = new ArrayList<>();
        axioms.add(DATA.getOWLSubClassOfAxiom(SUBJECT, A));
        axioms.add(DATA.getOWLSubClassOfAxiom(A, SUBJECT));
        axioms.add(DATA.getOWLSubClassOfAxiom(C, DATA.getOWLObjectSomeValuesFrom(PART, SUBJECT)));
        axioms.add(DATA.getOWLEquivalentClassesAxiom(SUBJECT, A));
        axioms.add(DATA.getOWLEquivalentClassesAxiom(A, B, SUBJECT));
        axioms.add(DATA.getOWLEquivalentClassesAxiom(A, DATA.getOWLObjectSomeValuesFrom(PART, SUBJECT)));
        axioms.add(DATA.getOWLDisjointClassesAxiom(SUBJECT, A));
        axioms.add(DATA.getOWLDisjointClassesAxiom(A, B, SUBJECT));
        axioms.add(DATA.getOWLDisjointUnionAxiom(SUBJECT, Set.of(A, B)));
        axioms.add(DATA.getOWLDisjointUnionAxiom(A, Set.of(SUBJECT, B)));
        axioms.add(DATA.getOWLSubClassOfAxiom(SUBJECT, B, Set.of(note)));
        axioms.add(DATA.getOWLAnnotationAssertionAxiom(
                DATA.getRDFSComment(), SUBJECT.getIRI(), DATA.getOWLLiteral("note"), Set.of(note)));
        return List.copyOf(axioms);
    }

    private static Set<OWLAxiom> allCandidates(ProjectOntologies ontologies, OWLClass subject) {
        Set<OWLAxiom> candidates = new LinkedHashSet<>();
        ontologies.referencingAxioms(subject).forEach(candidates::add);
        ontologies.annotationAssertions(subject.getIRI()).forEach(candidates::add);
        candidates.add(DATA.getOWLDeclarationAxiom(subject));
        return candidates;
    }

    private static Set<OWLAxiom> writeFrame(Set<OWLAxiom> axioms) {
        try {
            OWLOntology view = OWLManager.createOWLOntologyManager().createOntology();
            view.addAxioms(axioms);
            ManchesterOWLSyntaxFrameRenderer frameRenderer =
                    new ManchesterOWLSyntaxFrameRenderer(view, new StringWriter(), new LocalNameProvider());
            frameRenderer.setRenderExtensions(false);
            return Set.copyOf(new HashSet<>(frameRenderer.writeFrame(SUBJECT)));
        } catch (OWLOntologyCreationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static final class LocalNameProvider implements ShortFormProvider {
        @Override
        public String getShortForm(org.semanticweb.owlapi.model.OWLEntity entity) {
            return entity.getIRI().getFragment();
        }

        @Override
        public void dispose() {}
    }
}
