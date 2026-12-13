package wprebuild.kernel.shortform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotationAssertionAxiom;
import org.semanticweb.owlapi.model.OWLAnnotationProperty;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.vocab.OWL2Datatype;
import org.semanticweb.owlapi.vocab.OWLRDFVocabulary;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.change.RemoveAxiom;
import wprebuild.kernel.ontology.MutableProjectOntologies;
import wprebuild.kernel.ontology.OwlApiProjectOntologies;

/**
 * BS-26. Display names reverse-lookup signature entities and built-ins without scanning the
 * signature.
 */
class BS26_DisplayNameLookupTest {

    private static final OWLDataFactory DATA = OWLManager.getOWLDataFactory();

    private static final OntologyKey FIRST = OntologyKey.of(1);

    private static final IRI RDFS_LABEL = OWLRDFVocabulary.RDFS_LABEL.getIRI();

    private static final DisplayNameSetting LABEL_EN = new DisplayNameSetting(RDFS_LABEL, "en");

    private static final List<DisplayNameSetting> ENGLISH = List.of(LABEL_EN);

    private static final OWLClass TRAY = cls("http://example.org/Tray");

    private static final OWLClass BIN = cls("http://example.org/Bin");

    private static final OWLObjectProperty HANDLE = DATA.getOWLObjectProperty(IRI.create("http://example.org/Handle"));

    @Test
    void labelled_entity_is_found_by_its_display_name() {
        DisplayNameView view = loaded(declaration(TRAY), add(label(TRAY, "en", "Tray")));

        assertThat(view.entitiesNamed("Tray")).containsExactly(TRAY);
    }

    @Test
    void renamed_entity_is_found_only_under_the_new_display_name() {
        Harness harness = new Harness();
        OWLAnnotationAssertionAxiom original = label(TRAY, "en", "Tray");
        harness.apply(declaration(TRAY), add(original));
        harness.view.rebuild(harness.ontologies);

        harness.apply(new RemoveAxiom(FIRST, original), add(label(TRAY, "en", "Bin")));

        assertThat(harness.view.entitiesNamed("Tray")).isEmpty();
        assertThat(harness.view.entitiesNamed("Bin")).containsExactly(TRAY);
    }

    @Test
    void entity_removed_from_the_signature_is_not_found() {
        Harness harness = new Harness();
        OWLAnnotationAssertionAxiom labelled = label(TRAY, "en", "Tray");
        AddAxiom declared = declaration(TRAY);
        harness.apply(declared, add(labelled));
        harness.view.rebuild(harness.ontologies);

        harness.apply(new RemoveAxiom(FIRST, labelled), new RemoveAxiom(FIRST, declared.owlAxiom()));

        assertThat(harness.view.entitiesNamed("Tray")).isEmpty();
    }

    @Test
    void two_entities_that_share_a_display_name_are_both_returned() {
        DisplayNameView view = loaded(
                declaration(TRAY), declaration(BIN), add(label(TRAY, "en", "Box")), add(label(BIN, "en", "Box")));

        assertThat(view.entitiesNamed("Box")).containsExactlyInAnyOrder(TRAY, BIN);
    }

    @Test
    void class_and_property_that_share_a_display_name_are_both_returned() {
        DisplayNameView view = loaded(
                declaration(TRAY),
                declaration(HANDLE),
                add(label(TRAY, "en", "Handle")),
                add(label(HANDLE, "en", "Handle")));

        assertThat(view.entitiesNamed("Handle")).containsExactlyInAnyOrder(TRAY, HANDLE);
    }

    @Test
    void built_in_entities_are_found_by_prefixed_name() {
        DisplayNameView view = loaded(new OntologyChange[0]);

        assertThat(view.entitiesNamed("owl:Thing")).contains(DATA.getOWLThing());
        assertThat(view.entitiesNamed("rdfs:label")).contains(DATA.getOWLAnnotationProperty(RDFS_LABEL));
        assertThat(view.entitiesNamed("xsd:string")).contains(DATA.getOWLDatatype(OWL2Datatype.XSD_STRING.getIRI()));
    }

    @Test
    void labelled_entity_sharing_a_built_in_prefixed_name_is_returned_with_the_built_in() {
        DisplayNameView view = loaded(declaration(TRAY), add(label(TRAY, "en", "owl:Thing")));

        assertThat(view.entitiesNamed("owl:Thing")).containsExactlyInAnyOrder(TRAY, DATA.getOWLThing());
    }

    @Test
    void unlabelled_entity_is_found_by_its_iri_fragment() {
        DisplayNameView view = loaded(declaration(TRAY));

        assertThat(view.entitiesNamed("Tray")).containsExactly(TRAY);
    }

    @Test
    void lookup_is_case_sensitive_and_does_not_trim() {
        DisplayNameView view = loaded(declaration(TRAY), add(label(TRAY, "en", "Tray")));

        assertThat(view.entitiesNamed("Tray")).containsExactly(TRAY);
        assertThat(view.entitiesNamed("tray")).isEmpty();
        assertThat(view.entitiesNamed(" Tray")).isEmpty();
    }

    @Test
    void unknown_name_returns_an_empty_immutable_set() {
        DisplayNameView view = loaded(declaration(TRAY), add(label(TRAY, "en", "Tray")));

        Set<OWLEntity> found = view.entitiesNamed("missing");

        assertThat(found).isEmpty();
        assertThat(found).isUnmodifiable();
        assertThat(view.entitiesNamed("Tray")).isUnmodifiable();
    }

    @Test
    void queries_fail_before_a_snapshot() {
        DisplayNameView view = new DisplayNameView(ENGLISH);

        assertThatThrownBy(() -> view.entitiesNamed("Tray"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("rebuilt");
    }

    @Test
    void null_display_name_is_rejected() {
        DisplayNameView view = loaded(new OntologyChange[0]);

        assertThatThrownBy(() -> view.entitiesNamed(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("displayName");
    }

    private static DisplayNameView loaded(OntologyChange... changes) {
        Harness harness = new Harness();
        harness.apply(changes);
        harness.view.rebuild(harness.ontologies);
        return harness.view;
    }

    private static AddAxiom declaration(OWLEntity entity) {
        return new AddAxiom(FIRST, DATA.getOWLDeclarationAxiom(entity));
    }

    private static AddAxiom add(OWLAnnotationAssertionAxiom axiom) {
        return new AddAxiom(FIRST, axiom);
    }

    private static OWLAnnotationAssertionAxiom label(OWLEntity entity, String lang, String text) {
        OWLAnnotationProperty property = DATA.getOWLAnnotationProperty(RDFS_LABEL);
        return DATA.getOWLAnnotationAssertionAxiom(
                property, entity.getIRI(), lang.isEmpty() ? DATA.getOWLLiteral(text) : DATA.getOWLLiteral(text, lang));
    }

    private static OWLClass cls(String iri) {
        return DATA.getOWLClass(IRI.create(iri));
    }

    private static final class Harness {

        private final MutableProjectOntologies ontologies = OwlApiProjectOntologies.empty();

        private final DisplayNameView view = new DisplayNameView(ENGLISH);

        private Harness() {
            ontologies.apply(List.of(new DeclareOntology(FIRST, Optional.empty(), Optional.empty())));
            view.rebuild(ontologies);
        }

        private void apply(OntologyChange... changes) {
            List<OntologyChange> batch = List.of(changes);
            ontologies.apply(batch);
            view.onApplied(batch, ontologies);
        }
    }
}
