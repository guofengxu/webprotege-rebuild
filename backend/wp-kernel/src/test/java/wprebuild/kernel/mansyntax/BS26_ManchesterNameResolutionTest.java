package wprebuild.kernel.mansyntax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.DATA;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.cls;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.declaration;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.emptyProject;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.label;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.names;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotationAssertionAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLLiteral;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;
import wprebuild.kernel.iri.FreshEntityIri;
import wprebuild.kernel.ontology.MutableProjectOntologies;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * BS-26. Fresh entities, IRIs, built-in prefixes, display names, and non-name tokens.
 */
class BS26_ManchesterNameResolutionTest {

    private static final OWLClass TRAY = cls("Tray");

    private static final OWLClass BIN = cls("Bin");

    private final ManchesterFrameParser parser = new ManchesterFrameParser();

    @Test
    void fresh_entity_is_preferred_over_an_existing_entity_of_the_same_name() {
        MutableProjectOntologies ontologies =
                project(declaration(TRAY), label(TRAY, "Tray"), declaration(BIN), label(BIN, "Bin"));
        FreshEntityRequest fresh = new FreshEntityRequest("Bin", EntityType.CLASS);
        OWLClass minted = DATA.getOWLClass(fresh.temporaryIri(""));

        ManchesterFrameParser.ParsedFrame parsed =
                parser.parse("Class: Tray\nSubClassOf: Bin\n", TRAY, ontologies, names(ontologies), List.of(fresh), "");

        assertThat(parsed.axioms())
                .anyMatch(axiom -> axiom instanceof OWLSubClassOfAxiom sub
                        && sub.getSuperClass().equals(minted));
        assertThat(parsed.axioms())
                .noneMatch(axiom -> axiom instanceof OWLSubClassOfAxiom sub
                        && sub.getSuperClass().equals(BIN));
    }

    @Test
    void angle_bracket_iri_resolves_only_when_the_entity_is_in_the_signature() {
        MutableProjectOntologies ontologies =
                project(declaration(TRAY), label(TRAY, "Tray"), declaration(BIN), label(BIN, "Bin"));
        DisplayNameView view = names(ontologies);

        ManchesterFrameParser.ParsedFrame parsed = parser.parse(
                "Class: Tray\nSubClassOf: <http://example.org/Bin>\n", TRAY, ontologies, view, List.of(), "");

        assertThat(parsed.axioms())
                .anyMatch(axiom -> axiom instanceof OWLSubClassOfAxiom sub
                        && sub.getSuperClass().equals(BIN));

        assertThatThrownBy(() -> parser.parse(
                        "Class: Tray\nSubClassOf: <http://example.org/Missing>\n",
                        TRAY,
                        ontologies,
                        view,
                        List.of(),
                        ""))
                .isInstanceOf(ManchesterSyntaxException.class);
    }

    @Test
    void built_in_prefixed_name_resolves_without_being_in_the_signature() {
        MutableProjectOntologies ontologies = project(declaration(TRAY), label(TRAY, "Tray"));

        ManchesterFrameParser.ParsedFrame parsed = parser.parse(
                "Class: Tray\nSubClassOf: owl:Thing\n", TRAY, ontologies, names(ontologies), List.of(), "");

        assertThat(parsed.axioms())
                .anyMatch(axiom -> axiom instanceof OWLSubClassOfAxiom sub
                        && sub.getSuperClass().equals(DATA.getOWLThing()));
    }

    @Test
    void duplicate_display_name_is_not_resolved_and_candidates_are_recorded() {
        OWLClass crate = cls("Crate");
        MutableProjectOntologies ontologies = project(
                declaration(TRAY),
                label(TRAY, "Tray"),
                declaration(BIN),
                label(BIN, "Box"),
                declaration(crate),
                label(crate, "Box"));

        assertThatThrownBy(() -> parser.parse(
                        "Class: Tray\nSubClassOf: Box\n", TRAY, ontologies, names(ontologies), List.of(), ""))
                .isInstanceOf(ManchesterSyntaxException.class)
                .satisfies(thrown -> {
                    ManchesterSyntaxError error = ((ManchesterSyntaxException) thrown).error();
                    assertThat(error.ambiguousEntities()).containsExactlyInAnyOrder(BIN, crate);
                });
    }

    @Test
    void literal_token_is_not_resolved_even_when_a_display_name_matches_it() {
        OWLClass quoted = cls("Quoted");
        MutableProjectOntologies ontologies =
                project(declaration(TRAY), label(TRAY, "Tray"), declaration(quoted), label(quoted, "\"x\""));

        ManchesterFrameParser.ParsedFrame parsed = parser.parse(
                "Class: Tray\nAnnotations: rdfs:comment \"x\"\n", TRAY, ontologies, names(ontologies), List.of(), "");

        assertThat(parsed.axioms())
                .anyMatch(axiom -> axiom instanceof OWLAnnotationAssertionAxiom assertion
                        && assertion.getSubject().equals(TRAY.getIRI())
                        && assertion.getValue() instanceof OWLLiteral literal
                        && literal.getLiteral().equals("x"));
        assertThat(parsed.axioms()).noneMatch(axiom -> axiom.getSignature().contains(quoted));
    }

    @Test
    void eof_token_is_not_resolved_even_when_a_display_name_matches_it() {
        OWLClass eof = cls("Eof");
        MutableProjectOntologies ontologies =
                project(declaration(TRAY), label(TRAY, "Tray"), declaration(eof), label(eof, "|EOF|"));

        assertThatThrownBy(() ->
                        parser.parse("Class: Tray\nSubClassOf:\n", TRAY, ontologies, names(ontologies), List.of(), ""))
                .isInstanceOf(ManchesterSyntaxException.class)
                .satisfies(thrown -> {
                    ManchesterSyntaxError error = ((ManchesterSyntaxException) thrown).error();
                    assertThat(error.token()).isEmpty();
                    assertThat(error.ambiguousEntities()).isEmpty();
                });
    }

    @Test
    void duplicate_fresh_names_are_rejected_even_when_types_differ() {
        MutableProjectOntologies ontologies = project(declaration(TRAY), label(TRAY, "Tray"));
        List<FreshEntityRequest> fresh = List.of(
                new FreshEntityRequest("Bin", EntityType.CLASS),
                new FreshEntityRequest("Bin", EntityType.OBJECT_PROPERTY));

        assertThatThrownBy(() -> parser.parse("Class: Tray\n", TRAY, ontologies, names(ontologies), fresh, ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("duplicate");
    }

    @Test
    void datatype_fresh_entity_is_rejected() {
        assertThatThrownBy(() -> new FreshEntityRequest("Code", EntityType.DATATYPE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not supported");
    }

    @Test
    void empty_fresh_entity_name_is_rejected() {
        assertThatThrownBy(() -> new FreshEntityRequest("", EntityType.CLASS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty");
    }

    @Test
    void temporary_iri_uses_lang_tag_manchester_discriminator_and_no_parent() {
        FreshEntityRequest request = new FreshEntityRequest("Bin", EntityType.CLASS);

        IRI iri = request.temporaryIri("en");
        FreshEntityIri parsed = FreshEntityIri.parse(iri).orElseThrow();

        assertThat(parsed.suppliedName()).isEqualTo("Bin");
        assertThat(parsed.langTag()).isEqualTo("en");
        assertThat(parsed.discriminator()).isEqualTo("manchester");
        assertThat(parsed.parentIris()).isEmpty();
        assertThat(request.temporaryIri("").toString()).contains("langTag=");
    }

    @Test
    void quoted_display_name_is_resolved() {
        MutableProjectOntologies ontologies =
                project(declaration(TRAY), label(TRAY, "Alpha one"), declaration(BIN), label(BIN, "Bin"));

        ManchesterFrameParser.ParsedFrame parsed = parser.parse(
                "Class: 'Alpha one'\nSubClassOf: Bin\n", TRAY, ontologies, names(ontologies), List.of(), "");

        assertThat(parsed.axioms())
                .anyMatch(axiom -> axiom instanceof OWLSubClassOfAxiom sub
                        && sub.getSubClass().equals(TRAY));
    }

    private static MutableProjectOntologies project(org.semanticweb.owlapi.model.OWLAxiom... axioms) {
        MutableProjectOntologies ontologies = emptyProject();
        wprebuild.kernel.mansyntax.ManchesterFrameHarness.apply(ontologies, axioms);
        return ontologies;
    }
}
