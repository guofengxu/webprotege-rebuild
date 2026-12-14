package wprebuild.kernel.mansyntax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.DATA;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.FIRST;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.SECOND;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.add;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.cls;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.declaration;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.emptyProject;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.label;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.names;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotationProperty;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataProperty;
import org.semanticweb.owlapi.model.OWLDatatype;
import org.semanticweb.owlapi.model.OWLNamedIndividual;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;
import wprebuild.kernel.ontology.MutableProjectOntologies;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * BS-25. Frame rendering for the five first-release entity types, name writing, normalisation, and
 * single-axiom rendering.
 */
class BS25_ManchesterFrameRenderTest {

    private final ManchesterFrameRenderer renderer = new ManchesterFrameRenderer();

    @Test
    void class_frame_renders_without_error() {
        OWLClass tray = cls("Tray");
        OWLClass bin = cls("Bin");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(
                add(declaration(tray)),
                add(declaration(bin)),
                add(label(tray, "Tray")),
                add(DATA.getOWLSubClassOfAxiom(tray, bin))));

        ManchesterFrameRenderer.RenderedFrame frame = renderer.render(ontologies, names(ontologies), tray);

        assertThat(frame.text()).contains("Class:");
        assertThat(frame.text()).contains("Tray");
        assertThat(frame.tooLarge()).isFalse();
        assertThat(frame.axioms()).isUnmodifiable();
        assertThat(frame.axioms()).anyMatch(OWLSubClassOfAxiom.class::isInstance);
    }

    @Test
    void object_property_frame_renders_without_error() {
        OWLObjectProperty handle = DATA.getOWLObjectProperty(IRI.create("http://example.org/Handle"));
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(handle)), add(label(handle, "Handle"))));

        ManchesterFrameRenderer.RenderedFrame frame = renderer.render(ontologies, names(ontologies), handle);

        assertThat(frame.text()).contains("ObjectProperty:");
        assertThat(frame.text()).contains("Handle");
    }

    @Test
    void data_property_frame_renders_without_error() {
        OWLDataProperty weight = DATA.getOWLDataProperty(IRI.create("http://example.org/Weight"));
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(weight)), add(label(weight, "Weight"))));

        ManchesterFrameRenderer.RenderedFrame frame = renderer.render(ontologies, names(ontologies), weight);

        assertThat(frame.text()).contains("DataProperty:");
        assertThat(frame.text()).contains("Weight");
    }

    @Test
    void annotation_property_frame_renders_without_error() {
        OWLAnnotationProperty note = DATA.getOWLAnnotationProperty(IRI.create("http://example.org/Note"));
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(
                add(declaration(note)),
                add(label(note, "Note")),
                add(DATA.getOWLAnnotationPropertyDomainAxiom(note, IRI.create("http://example.org/Tray"))),
                add(DATA.getOWLAnnotationPropertyRangeAxiom(
                        note, IRI.create("http://www.w3.org/2001/XMLSchema#string")))));

        ManchesterFrameRenderer.RenderedFrame frame = renderer.render(ontologies, names(ontologies), note);

        assertThat(frame.text()).contains("AnnotationProperty:");
        assertThat(frame.text()).contains("Note");
        assertThat(frame.text()).contains("Domain:");
        assertThat(frame.text()).contains("Range:");
    }

    @Test
    void named_individual_frame_renders_without_error() {
        OWLNamedIndividual pallet = DATA.getOWLNamedIndividual(IRI.create("http://example.org/Pallet1"));
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(pallet)), add(label(pallet, "Pallet1"))));

        ManchesterFrameRenderer.RenderedFrame frame = renderer.render(ontologies, names(ontologies), pallet);

        assertThat(frame.text()).contains("Individual:");
        assertThat(frame.text()).contains("Pallet1");
    }

    @Test
    void datatype_subject_is_rejected() {
        OWLDatatype datatype = DATA.getOWLDatatype(IRI.create("http://example.org/Code"));
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(datatype))));

        assertThatThrownBy(() -> renderer.render(ontologies, names(ontologies), datatype))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not supported");
    }

    @Test
    void axioms_from_two_ontologies_are_merged_into_one_frame() {
        OWLClass tray = cls("Tray");
        OWLClass bin = cls("Bin");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(
                add(FIRST, declaration(tray)),
                add(FIRST, label(tray, "Tray")),
                add(FIRST, DATA.getOWLSubClassOfAxiom(tray, bin)),
                add(
                        SECOND,
                        DATA.getOWLAnnotationAssertionAxiom(
                                DATA.getRDFSComment(), tray.getIRI(), DATA.getOWLLiteral("stackable")))));

        ManchesterFrameRenderer.RenderedFrame frame = renderer.render(ontologies, names(ontologies), tray);

        assertThat(frame.text()).contains("SubClassOf:");
        assertThat(frame.text()).contains("stackable");
        assertThat(frame.text()).doesNotContain("SuperClassOf:");
        assertThat(frame.text()).doesNotContain("[in ");
    }

    @Test
    void rendered_text_is_normalised() {
        OWLClass tray = cls("Tray");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(tray)), add(label(tray, "Tray"))));

        String text = renderer.render(ontologies, names(ontologies), tray).text();

        assertThat(text).doesNotContain(" \n");
        assertThat(text).doesNotContain("\n\n\n");
        assertThat(text).startsWith("Class:");
        assertThat(text).endsWith("\n");
        assertThat(text.charAt(text.length() - 2)).isNotEqualTo('\n');
    }

    @Test
    void unique_bare_display_name_is_written_as_is() {
        OWLClass tray = cls("Tray");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(tray)), add(label(tray, "Tray"))));

        assertThat(renderer.render(ontologies, names(ontologies), tray).text()).contains("Class: Tray");
    }

    @Test
    void unique_display_name_with_space_is_quoted() {
        OWLClass tray = cls("Tray");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(tray)), add(label(tray, "Alpha one"))));

        assertThat(renderer.render(ontologies, names(ontologies), tray).text()).contains("Class: 'Alpha one'");
    }

    @Test
    void keyword_display_name_is_quoted_even_without_a_trailing_colon() {
        OWLClass tray = cls("Tray");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(tray)), add(label(tray, "Class"))));

        assertThat(renderer.render(ontologies, names(ontologies), tray).text()).contains("Class: 'Class'");
    }

    @Test
    void keyword_display_name_with_a_colon_is_quoted() {
        OWLClass tray = cls("Tray");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(tray)), add(label(tray, "SubClassOf:"))));

        assertThat(renderer.render(ontologies, names(ontologies), tray).text()).contains("Class: 'SubClassOf:'");
    }

    @Test
    void display_name_sharing_a_built_in_prefixed_name_is_written_as_an_iri() {
        OWLClass tray = cls("Tray");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(tray)), add(label(tray, "owl:Thing"))));

        String text = renderer.render(ontologies, names(ontologies), tray).text();

        assertThat(text).contains("Class: <http://example.org/Tray>");
        assertThat(text).doesNotContain("Class: owl:Thing");
        assertThat(text).doesNotContain("Class: 'owl:Thing'");
    }

    @Test
    void built_in_entity_in_the_frame_keeps_its_prefixed_name() {
        OWLClass tray = cls("Tray");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(
                add(declaration(tray)),
                add(label(tray, "Tray")),
                add(DATA.getOWLSubClassOfAxiom(tray, DATA.getOWLThing()))));

        assertThat(renderer.render(ontologies, names(ontologies), tray).text()).contains("owl:Thing");
    }

    @Test
    void display_name_containing_hash_or_colon_is_quoted() {
        OWLClass hashed = cls("Hashed");
        OWLClass colon = cls("Colon");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(
                add(declaration(hashed)),
                add(declaration(colon)),
                add(label(hashed, "Tray#1")),
                add(label(colon, "ex:Tray"))));
        DisplayNameView view = names(ontologies);

        assertThat(renderer.render(ontologies, view, hashed).text()).contains("Class: 'Tray#1'");
        assertThat(renderer.render(ontologies, view, colon).text()).contains("Class: 'ex:Tray'");
    }

    @Test
    void duplicate_display_name_or_embedded_quote_is_written_as_an_iri() {
        OWLClass tray = cls("Tray");
        OWLClass bin = cls("Bin");
        OWLClass quoted = cls("Quoted");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(
                add(declaration(tray)),
                add(declaration(bin)),
                add(declaration(quoted)),
                add(label(tray, "Box")),
                add(label(bin, "Box")),
                add(label(quoted, "O'Brien"))));
        DisplayNameView view = names(ontologies);

        assertThat(renderer.render(ontologies, view, tray).text()).contains("Class: <http://example.org/Tray>");
        assertThat(renderer.render(ontologies, view, quoted).text()).contains("Class: <http://example.org/Quoted>");
    }

    @Test
    void reverse_and_nested_references_are_not_emitted_as_superclass_of() {
        OWLClass tray = cls("Tray");
        OWLClass other = cls("Other");
        OWLObjectProperty hasPart = DATA.getOWLObjectProperty(IRI.create("http://example.org/hasPart"));
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(
                add(declaration(tray)),
                add(label(tray, "Tray")),
                add(DATA.getOWLSubClassOfAxiom(other, tray)),
                add(DATA.getOWLSubClassOfAxiom(other, DATA.getOWLObjectSomeValuesFrom(hasPart, tray)))));

        String text = renderer.render(ontologies, names(ontologies), tray).text();

        assertThat(text).doesNotContain("SuperClassOf:");
        assertThat(text).doesNotContain("[in ");
        assertThat(text).doesNotContain("hasPart");
    }

    @Test
    void too_large_is_true_when_normalised_text_exceeds_two_hundred_thousand_characters() {
        OWLClass tray = cls("Tray");
        String huge = "x".repeat(200_001);
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(
                add(declaration(tray)),
                add(DATA.getOWLAnnotationAssertionAxiom(
                        DATA.getRDFSComment(), tray.getIRI(), DATA.getOWLLiteral(huge)))));

        ManchesterFrameRenderer.RenderedFrame frame = renderer.render(ontologies, names(ontologies), tray);

        assertThat(frame.text().length()).isGreaterThan(200_000);
        assertThat(frame.tooLarge()).isTrue();
    }

    @Test
    void render_axiom_uses_the_same_name_writing() {
        OWLClass tray = cls("Tray");
        OWLClass bin = cls("Bin");
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(
                add(declaration(tray)), add(declaration(bin)), add(label(tray, "Alpha one")), add(label(bin, "Bin"))));
        OWLAxiom axiom = DATA.getOWLSubClassOfAxiom(tray, bin);

        String text = renderer.renderAxiom(axiom, names(ontologies));

        assertThat(text).contains("'Alpha one'");
        assertThat(text).contains("Bin");
        assertThat(text).containsIgnoringCase("SubClassOf");
    }

    @Test
    void framed_returns_write_frame_axioms_for_the_supplied_set() {
        OWLClass tray = cls("Tray");
        OWLClass other = cls("Other");
        OWLAxiom subclass = DATA.getOWLSubClassOfAxiom(tray, DATA.getOWLThing());
        OWLAxiom reverse = DATA.getOWLSubClassOfAxiom(other, tray);
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(tray)), add(label(tray, "Tray"))));

        Set<OWLAxiom> framed = renderer.framed(List.of(subclass, reverse), tray, names(ontologies));

        assertThat(framed).contains(subclass);
        assertThat(framed).doesNotContain(reverse);
    }
}
