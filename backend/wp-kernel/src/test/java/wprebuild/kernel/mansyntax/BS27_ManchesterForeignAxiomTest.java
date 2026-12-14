package wprebuild.kernel.mansyntax;

import static org.assertj.core.api.Assertions.assertThat;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.DATA;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.cls;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.declaration;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.emptyProject;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.label;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.names;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotationAssertionAxiom;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDeclarationAxiom;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;
import wprebuild.kernel.ontology.MutableProjectOntologies;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * BS-27. Axioms that would not appear in the subject's Frame are listed as foreign, in OWLObject
 * order. Whether they are rejected is P7-04.
 */
class BS27_ManchesterForeignAxiomTest {

    private static final OWLClass TRAY = cls("Tray");

    private static final OWLClass BIN = cls("Bin");

    private static final OWLClass CRATE = cls("Crate");

    private final ManchesterFrameParser parser = new ManchesterFrameParser();

    @Test
    void subject_annotation_assertion_is_not_foreign() {
        MutableProjectOntologies ontologies = project(declaration(TRAY), label(TRAY, "Tray"));

        ManchesterFrameParser.ParsedFrame parsed = parser.parse(
                "Class: Tray\nAnnotations: rdfs:comment \"stackable\"\n",
                TRAY,
                ontologies,
                names(ontologies),
                List.of(),
                "");

        assertThat(parsed.foreign()).isEmpty();
        assertThat(parsed.axioms())
                .anyMatch(axiom -> axiom instanceof OWLAnnotationAssertionAxiom assertion
                        && assertion.getSubject().equals(TRAY.getIRI()));
    }

    @Test
    void axiom_annotation_on_a_subject_frame_axiom_is_not_foreign() {
        MutableProjectOntologies ontologies =
                project(declaration(TRAY), label(TRAY, "Tray"), declaration(BIN), label(BIN, "Bin"));

        ManchesterFrameParser.ParsedFrame parsed =
                parser.parse("""
                Class: Tray
                SubClassOf:
                    Annotations: rdfs:comment "note"
                    Bin
                """, TRAY, ontologies, names(ontologies), List.of(), "");

        assertThat(parsed.foreign()).isEmpty();
        assertThat(parsed.axioms())
                .anyMatch(axiom -> axiom instanceof OWLSubClassOfAxiom sub
                        && !sub.annotationsAsList().isEmpty()
                        && sub.getSubClass().equals(TRAY));
    }

    @Test
    void other_entity_frame_and_its_declaration_are_foreign() {
        MutableProjectOntologies ontologies =
                project(declaration(TRAY), label(TRAY, "Tray"), declaration(BIN), label(BIN, "Bin"));

        ManchesterFrameParser.ParsedFrame parsed =
                parser.parse("""
                Class: Tray
                SubClassOf: owl:Thing

                Class: Bin
                SubClassOf: owl:Thing
                """, TRAY, ontologies, names(ontologies), List.of(), "");

        assertThat(parsed.foreign())
                .anyMatch(axiom -> axiom instanceof OWLDeclarationAxiom declaration
                        && declaration.getEntity().equals(BIN));
        assertThat(parsed.foreign())
                .anyMatch(axiom -> axiom instanceof OWLSubClassOfAxiom sub
                        && sub.getSubClass().equals(BIN));
        assertThat(parsed.axioms()).containsAll(parsed.foreign());
    }

    @Test
    void frame_header_type_mismatch_is_foreign() {
        OWLObjectProperty trayProperty = DATA.getOWLObjectProperty(TRAY.getIRI());
        MutableProjectOntologies ontologies =
                project(declaration(TRAY), label(TRAY, "Tray"), declaration(trayProperty));

        ManchesterFrameParser.ParsedFrame parsed =
                parser.parse("ObjectProperty: Tray\n", TRAY, ontologies, names(ontologies), List.of(), "");

        assertThat(parsed.foreign()).isNotEmpty();
        assertThat(parsed.foreign())
                .anyMatch(axiom -> axiom instanceof OWLDeclarationAxiom declaration
                        && declaration.getEntity().isOWLObjectProperty()
                        && declaration.getEntity().getIRI().equals(TRAY.getIRI()));
    }

    @Test
    void nested_only_mention_of_the_subject_is_foreign() {
        OWLObjectProperty hasPart = DATA.getOWLObjectProperty(IRI.create("http://example.org/hasPart"));
        MutableProjectOntologies ontologies = project(
                declaration(TRAY),
                label(TRAY, "Tray"),
                declaration(BIN),
                label(BIN, "Bin"),
                declaration(hasPart),
                label(hasPart, "hasPart"));

        ManchesterFrameParser.ParsedFrame parsed =
                parser.parse("""
                Class: Tray

                Class: Bin
                SubClassOf: hasPart some Tray
                """, TRAY, ontologies, names(ontologies), List.of(), "");

        assertThat(parsed.foreign())
                .anyMatch(axiom -> axiom instanceof OWLSubClassOfAxiom sub
                        && sub.getSubClass().equals(BIN)
                        && sub.getSuperClass().containsEntityInSignature(TRAY));
    }

    @Test
    void foreign_axioms_are_sorted_by_owl_object_order() {
        MutableProjectOntologies ontologies = project(
                declaration(TRAY),
                label(TRAY, "Tray"),
                declaration(BIN),
                label(BIN, "Bin"),
                declaration(CRATE),
                label(CRATE, "Crate"));
        DisplayNameView view = names(ontologies);

        ManchesterFrameParser.ParsedFrame parsed = parser.parse("""
                Class: Tray
                SubClassOf: owl:Thing

                Class: Crate
                SubClassOf: owl:Thing

                Class: Bin
                SubClassOf: owl:Thing
                """, TRAY, ontologies, view, List.of(), "");

        List<OWLAxiom> sorted = new ArrayList<>(parsed.foreign());
        sorted.sort(null);
        assertThat(parsed.foreign()).containsExactlyElementsOf(sorted);
        assertThat(parsed.foreign()).hasSizeGreaterThanOrEqualTo(2);
    }

    private static MutableProjectOntologies project(OWLAxiom... axioms) {
        MutableProjectOntologies ontologies = emptyProject();
        ManchesterFrameHarness.apply(ontologies, axioms);
        return ontologies;
    }
}
