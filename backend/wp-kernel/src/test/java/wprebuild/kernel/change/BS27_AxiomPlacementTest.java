package wprebuild.kernel.change;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import wprebuild.kernel.ontology.MutableProjectOntologies;
import wprebuild.kernel.ontology.OwlApiProjectOntologies;

/**
 * BS-27. New axioms land in one ontology: the only ontology a removal touched, else the
 * lowest-numbered ontology that already holds a Frame axiom, else the project target, else the
 * lowest-numbered ontology.
 */
class BS27_AxiomPlacementTest {

    private static final OWLDataFactory DATA = OWLManager.getOWLDataFactory();

    private static final OWLClass TRAY = DATA.getOWLClass(IRI.create("http://example.org/Tray"));

    private static final OWLAxiom SUBCLASS = DATA.getOWLSubClassOfAxiom(TRAY, DATA.getOWLThing());

    private static final OntologyKey TWO = OntologyKey.of(2);

    private static final OntologyKey TEN = OntologyKey.of(10);

    @Test
    void uses_the_single_ontology_a_removal_touched() {
        MutableProjectOntologies ontologies = project(TWO, TEN);
        ontologies.apply(List.of(new AddAxiom(TWO, SUBCLASS), new AddAxiom(TEN, SUBCLASS)));

        OntologyKey destination = AxiomPlacement.destination(ontologies, Set.of(SUBCLASS), Set.of(TEN), TWO);

        assertThat(destination).isEqualTo(TEN);
    }

    @Test
    void uses_the_lowest_numeric_ontology_that_already_holds_a_frame_axiom() {
        MutableProjectOntologies ontologies = project(TEN, TWO);
        ontologies.apply(List.of(new AddAxiom(TEN, SUBCLASS), new AddAxiom(TWO, SUBCLASS)));

        OntologyKey destination = AxiomPlacement.destination(ontologies, Set.of(SUBCLASS), Set.of(), TEN);

        assertThat(destination).isEqualTo(TWO);
    }

    @Test
    void falls_back_to_the_project_target_ontology() {
        MutableProjectOntologies ontologies = project(OntologyKey.of(1), TWO);

        OntologyKey destination = AxiomPlacement.destination(ontologies, Set.of(), Set.of(), TWO);

        assertThat(destination).isEqualTo(TWO);
    }

    @Test
    void falls_back_to_the_lowest_numeric_ontology_when_the_target_is_absent() {
        MutableProjectOntologies ontologies = project(TEN, TWO);

        OntologyKey destination = AxiomPlacement.destination(ontologies, Set.of(), Set.of(), OntologyKey.of(1));

        assertThat(destination).isEqualTo(TWO);
    }

    @Test
    void rejects_a_project_with_no_ontology() {
        assertThatThrownBy(() -> AxiomPlacement.destination(
                        OwlApiProjectOntologies.empty(), Set.of(), Set.of(), OntologyKey.of(1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no ontology");
    }

    private static MutableProjectOntologies project(OntologyKey... keys) {
        MutableProjectOntologies ontologies = OwlApiProjectOntologies.empty();
        List<OntologyChange> declared = new ArrayList<>();
        for (OntologyKey key : keys) {
            declared.add(new DeclareOntology(key, Optional.empty(), Optional.empty()));
        }
        ontologies.apply(declared);
        return ontologies;
    }
}
