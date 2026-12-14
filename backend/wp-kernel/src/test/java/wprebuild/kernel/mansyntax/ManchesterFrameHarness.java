package wprebuild.kernel.mansyntax;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotation;
import org.semanticweb.owlapi.model.OWLAnnotationAssertionAxiom;
import org.semanticweb.owlapi.model.OWLAnnotationProperty;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.vocab.OWLRDFVocabulary;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.ontology.MutableProjectOntologies;
import wprebuild.kernel.ontology.OwlApiProjectOntologies;
import wprebuild.kernel.shortform.DisplayNameSetting;
import wprebuild.kernel.shortform.DisplayNameView;

/** Shared project + display-name setup for BS-25 Manchester frame tests. */
final class ManchesterFrameHarness {

    static final OWLDataFactory DATA = OWLManager.getOWLDataFactory();

    static final OntologyKey FIRST = OntologyKey.of(1);

    static final OntologyKey SECOND = OntologyKey.of(2);

    static final IRI RDFS_LABEL = OWLRDFVocabulary.RDFS_LABEL.getIRI();

    static final List<DisplayNameSetting> ENGLISH = List.of(new DisplayNameSetting(RDFS_LABEL, "en"));

    private ManchesterFrameHarness() {}

    static MutableProjectOntologies emptyProject() {
        MutableProjectOntologies ontologies = OwlApiProjectOntologies.empty();
        ontologies.apply(List.of(
                new DeclareOntology(FIRST, Optional.empty(), Optional.empty()),
                new DeclareOntology(SECOND, Optional.empty(), Optional.empty())));
        return ontologies;
    }

    static DisplayNameView names(MutableProjectOntologies ontologies) {
        DisplayNameView view = new DisplayNameView(ENGLISH);
        view.rebuild(ontologies);
        return view;
    }

    static OWLClass cls(String local) {
        return DATA.getOWLClass(IRI.create("http://example.org/" + local));
    }

    static AddAxiom add(OntologyKey key, OWLAxiom axiom) {
        return new AddAxiom(key, axiom);
    }

    static AddAxiom add(OWLAxiom axiom) {
        return add(FIRST, axiom);
    }

    static OWLAxiom declaration(OWLEntity entity) {
        return DATA.getOWLDeclarationAxiom(entity);
    }

    static OWLAnnotationAssertionAxiom label(OWLEntity entity, String text) {
        OWLAnnotationProperty property = DATA.getOWLAnnotationProperty(RDFS_LABEL);
        return DATA.getOWLAnnotationAssertionAxiom(property, entity.getIRI(), DATA.getOWLLiteral(text, "en"));
    }

    static OWLAnnotation commentAnnotation(String text) {
        return DATA.getOWLAnnotation(DATA.getRDFSComment(), DATA.getOWLLiteral(text));
    }

    static void apply(MutableProjectOntologies ontologies, OWLAxiom... axioms) {
        List<OntologyChange> changes = new ArrayList<>();
        for (OWLAxiom axiom : axioms) {
            changes.add(add(axiom));
        }
        ontologies.apply(changes);
    }
}
