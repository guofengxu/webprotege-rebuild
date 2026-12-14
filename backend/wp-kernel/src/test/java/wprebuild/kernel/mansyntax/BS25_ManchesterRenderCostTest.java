package wprebuild.kernel.mansyntax;

import static org.assertj.core.api.Assertions.assertThat;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.DATA;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.add;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.cls;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.declaration;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.emptyProject;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.names;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.ontology.MutableProjectOntologies;

/**
 * BS-25. A class cited by 20 000 reverse and 20 000 nested subclass axioms copies at most
 * {@code |F(s)| + 16} axioms into the view ontology.
 */
class BS25_ManchesterRenderCostTest {

    private static final int REFERENCES = 20_000;

    @Test
    void heavily_referenced_class_copies_at_most_frame_size_plus_sixteen() {
        OWLClass subject = cls("Subject");
        OWLObjectProperty part = DATA.getOWLObjectProperty(IRI.create("http://example.org/part"));
        MutableProjectOntologies ontologies = emptyProject();
        List<OntologyChange> changes = new ArrayList<>(REFERENCES * 2 + 1);
        changes.add(add(declaration(subject)));
        for (int i = 0; i < REFERENCES; i++) {
            OWLClass reverse = DATA.getOWLClass(IRI.create("http://example.org/X" + i));
            OWLClass nested = DATA.getOWLClass(IRI.create("http://example.org/Y" + i));
            changes.add(add(DATA.getOWLSubClassOfAxiom(reverse, subject)));
            changes.add(add(DATA.getOWLSubClassOfAxiom(nested, DATA.getOWLObjectSomeValuesFrom(part, subject))));
        }
        ontologies.apply(changes);

        ManchesterFrameRenderer renderer = new ManchesterFrameRenderer();
        ManchesterFrameRenderer.RenderedFrame frame = renderer.render(ontologies, names(ontologies), subject);

        assertThat(renderer.lastCopiedIntoView())
                .isLessThanOrEqualTo(frame.axioms().size() + 16);
        assertThat(frame.text()).doesNotContain("SuperClassOf:");
    }
}
