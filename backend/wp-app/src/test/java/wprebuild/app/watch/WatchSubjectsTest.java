package wprebuild.app.watch;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotation;
import org.semanticweb.owlapi.model.OWLAnonymousIndividual;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.AddImport;
import wprebuild.kernel.change.AddOntologyAnnotation;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.change.RemoveAxiom;
import wprebuild.kernel.change.RemoveImport;
import wprebuild.kernel.change.RemoveOntologyAnnotation;
import wprebuild.kernel.ontology.OwlApiProjectOntologies;
import wprebuild.kernel.ontology.ProjectOntologies;

/** BS-22: axiom-subject extraction for watch matching (P6-84). */
class WatchSubjectsTest {

    private static final OntologyKey ONTOLOGY = OntologyKey.of(1);

    private static final IRI CLASS_A = IRI.create("http://example.org/A");
    private static final IRI CLASS_B = IRI.create("http://example.org/B");
    private static final IRI PART_OF = IRI.create("http://example.org/partOf");

    @Test
    void subclass_of_existential_only_yields_the_subclass() {
        OwlApiProjectOntologies ontologies = OwlApiProjectOntologies.empty();
        OWLDataFactory data = ontologies.dataFactory();
        OWLClass classA = data.getOWLClass(CLASS_A);
        OWLClass classB = data.getOWLClass(CLASS_B);
        OWLObjectProperty partOf = data.getOWLObjectProperty(PART_OF);
        OWLAxiom axiom = data.getOWLSubClassOfAxiom(classA, data.getOWLObjectSomeValuesFrom(partOf, classB));

        List<OWLEntity> subjects = WatchSubjects.of(List.of(new AddAxiom(ONTOLOGY, axiom)), ontologies);

        assertThat(subjects).containsExactly(classA);
    }

    @Test
    void label_change_yields_the_annotated_entity() {
        OwlApiProjectOntologies ontologies = OwlApiProjectOntologies.empty();
        OWLDataFactory data = ontologies.dataFactory();
        OWLClass classA = data.getOWLClass(CLASS_A);
        ontologies.apply(List.of(
                new DeclareOntology(ONTOLOGY, Optional.empty(), Optional.empty()),
                new AddAxiom(ONTOLOGY, data.getOWLDeclarationAxiom(classA))));
        OWLAxiom label =
                data.getOWLAnnotationAssertionAxiom(data.getRDFSLabel(), CLASS_A, data.getOWLLiteral("Alpha", "en"));

        List<OWLEntity> subjects = WatchSubjects.of(List.of(new AddAxiom(ONTOLOGY, label)), ontologies);

        assertThat(subjects).containsExactly(classA);
    }

    @Test
    void deleted_entity_type_comes_from_change_signature() {
        OwlApiProjectOntologies ontologies = OwlApiProjectOntologies.empty();
        OWLDataFactory data = ontologies.dataFactory();
        OWLClass classA = data.getOWLClass(CLASS_A);
        OWLAxiom declaration = data.getOWLDeclarationAxiom(classA);
        OWLAxiom label =
                data.getOWLAnnotationAssertionAxiom(data.getRDFSLabel(), CLASS_A, data.getOWLLiteral("gone", "en"));
        assertThat(ontologies.containsEntity(classA)).isFalse();

        List<OWLEntity> subjects = WatchSubjects.of(
                List.of(new RemoveAxiom(ONTOLOGY, declaration), new RemoveAxiom(ONTOLOGY, label)), ontologies);

        assertThat(subjects).containsExactly(classA);
    }

    @Test
    void gci_and_anonymous_individual_subjects_are_ignored() {
        OwlApiProjectOntologies ontologies = OwlApiProjectOntologies.empty();
        OWLDataFactory data = ontologies.dataFactory();
        OWLClass classA = data.getOWLClass(CLASS_A);
        OWLClass classB = data.getOWLClass(CLASS_B);
        OWLObjectProperty partOf = data.getOWLObjectProperty(PART_OF);
        OWLAxiom gci = data.getOWLSubClassOfAxiom(data.getOWLObjectSomeValuesFrom(partOf, classB), classA);
        OWLAnonymousIndividual anon = data.getOWLAnonymousIndividual("b1");
        OWLAxiom classAssertion = data.getOWLClassAssertionAxiom(classA, anon);

        List<OWLEntity> subjects = WatchSubjects.of(
                List.of(new AddAxiom(ONTOLOGY, gci), new AddAxiom(ONTOLOGY, classAssertion)), ontologies);

        assertThat(subjects).isEmpty();
    }

    @Test
    void ontology_annotation_and_import_changes_yield_no_subjects() {
        ProjectOntologies ontologies = OwlApiProjectOntologies.empty();
        OWLDataFactory data = ontologies.dataFactory();
        OWLAnnotation comment = data.getOWLAnnotation(data.getRDFSComment(), data.getOWLLiteral("note"));
        IRI imported = IRI.create("http://example.org/imported");

        List<OWLEntity> subjects = WatchSubjects.of(
                List.of(
                        new AddOntologyAnnotation(ONTOLOGY, comment),
                        new RemoveOntologyAnnotation(ONTOLOGY, comment),
                        new AddImport(ONTOLOGY, imported),
                        new RemoveImport(ONTOLOGY, imported)),
                ontologies);

        assertThat(subjects).isEmpty();
    }
}
