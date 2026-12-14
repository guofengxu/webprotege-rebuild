package wprebuild.kernel.mansyntax;

import static org.assertj.core.api.Assertions.assertThat;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.DATA;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.add;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.cls;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.declaration;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.emptyProject;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.label;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.names;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.model.OWLObjectSomeValuesFrom;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;
import wprebuild.kernel.ontology.MutableProjectOntologies;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * BS-29. Parse errors carry 1-based line and column, UTF-16 offset, token, and nesting depth.
 */
class BS29_ManchesterSyntaxErrorTest {

    private static final OWLClass TRAY = cls("Tray");

    private final ManchesterFrameParser parser = new ManchesterFrameParser();

    @Test
    void line_and_column_are_one_based_and_offset_matches_start_pos() {
        MutableProjectOntologies ontologies = project();
        String text = "Class: Tray\nSubClassOf:\n      Zzz\n";

        ManchesterSyntaxError error = error(text, ontologies);

        assertThat(error.line()).isEqualTo(3);
        assertThat(error.column()).isEqualTo(7);
        assertThat(error.offset()).isEqualTo(text.indexOf('Z'));
        assertThat(error.token()).contains("Zzz");
        assertThat(error.ontologyLocator()).isFalse();
    }

    @Test
    void eof_clears_the_token_and_rewrites_the_message() {
        MutableProjectOntologies ontologies = project();

        ManchesterSyntaxError error = error("Class: Tray\nSubClassOf:\n", ontologies);

        assertThat(error.token()).isEmpty();
        assertThat(error.message()).contains("end of description");
        assertThat(error.message()).doesNotContain("|EOF|");
        assertThat(error.expectedEntityTypes()).isEmpty();
    }

    @Test
    void keyword_token_has_no_expected_entity_types() {
        MutableProjectOntologies ontologies = project();

        ManchesterSyntaxError error = error("Class: Tray\nSubClassOf: some\n", ontologies);

        assertThat(error.token()).contains("some");
        assertThat(error.expectedEntityTypes()).isEmpty();
        assertThat(error.expectedKeywords()).isSorted();
    }

    @Test
    void uncoloned_section_keyword_has_no_expected_entity_types() {
        MutableProjectOntologies ontologies = project();

        ManchesterSyntaxError error = error("Class: Tray\nSubClassOf\n", ontologies);

        assertThat(error.token()).contains("SubClassOf");
        assertThat(error.expectedEntityTypes()).isEmpty();
    }

    @Test
    void ontology_locator_is_flagged_for_in_syntax() {
        MutableProjectOntologies ontologies = project();

        ManchesterSyntaxError error = error("Class: Tray\nSubClassOf: [in missing] owl:Thing\n", ontologies);

        assertThat(error.ontologyLocator()).isTrue();
    }

    @Test
    void trailing_some_without_a_filler_parses_as_owl_thing() {
        OWLObjectProperty hasPart = DATA.getOWLObjectProperty(IRI.create("http://example.org/hasPart"));
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(
                add(declaration(TRAY)),
                add(label(TRAY, "Tray")),
                add(declaration(hasPart)),
                add(label(hasPart, "hasPart"))));
        DisplayNameView view = names(ontologies);

        ManchesterFrameParser.ParsedFrame parsed =
                parser.parse("Class: Tray\nSubClassOf: hasPart some\n", TRAY, ontologies, view, List.of(), "");

        assertThat(parsed.axioms())
                .anyMatch(axiom -> axiom instanceof OWLSubClassOfAxiom sub
                        && sub.getSuperClass() instanceof OWLObjectSomeValuesFrom some
                        && some.getFiller().equals(DATA.getOWLThing()));
    }

    @Test
    void nesting_deeper_than_one_hundred_reports_the_offending_bracket() {
        MutableProjectOntologies ontologies = project();
        String prefix = "Class: Tray\nEquivalentTo: ";
        StringBuilder text = new StringBuilder(prefix);
        text.append("(".repeat(101));
        text.append("owl:Thing");
        text.append(")".repeat(101));
        text.append('\n');
        int offset = prefix.length() + 100;

        ManchesterSyntaxError error = error(text.toString(), ontologies);

        assertThat(error.message()).isEqualTo("nesting deeper than 100");
        assertThat(error.token()).contains("(");
        assertThat(error.offset()).isEqualTo(offset);
        assertThat(error.line()).isEqualTo(2);
        assertThat(error.column()).isEqualTo(1 + 100 + "EquivalentTo: ".length());
        assertThat(error.expectedEntityTypes()).isEmpty();
        assertThat(error.expectedKeywords()).isEmpty();
        assertThat(error.ambiguousEntities()).isEmpty();
        assertThat(error.ontologyLocator()).isFalse();
    }

    @Test
    void parentheses_inside_quotes_do_not_count_toward_nesting() {
        MutableProjectOntologies ontologies = project();
        String text = "Class: Tray\nAnnotations: rdfs:comment " + "\"" + "(".repeat(101) + "\"\n";

        ManchesterFrameParser.ParsedFrame parsed =
                parser.parse(text, TRAY, ontologies, names(ontologies), List.of(), "");

        assertThat(parsed.axioms()).isNotEmpty();
    }

    @Test
    void one_hundred_levels_of_nesting_are_allowed() {
        MutableProjectOntologies ontologies = project();
        StringBuilder text = new StringBuilder("Class: Tray\nEquivalentTo: ");
        text.append("(".repeat(100));
        text.append("owl:Thing");
        text.append(")".repeat(100));
        text.append('\n');

        ManchesterFrameParser.ParsedFrame parsed =
                parser.parse(text.toString(), TRAY, ontologies, names(ontologies), List.of(), "");

        assertThat(parsed.axioms()).isNotEmpty();
    }

    private ManchesterSyntaxError error(String text, MutableProjectOntologies ontologies) {
        try {
            parser.parse(text, TRAY, ontologies, names(ontologies), List.of(), "");
        } catch (ManchesterSyntaxException ex) {
            return ex.error();
        }
        throw new AssertionError("expected ManchesterSyntaxException for: " + text);
    }

    private static MutableProjectOntologies project() {
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(List.of(add(declaration(TRAY)), add(label(TRAY, "Tray"))));
        return ontologies;
    }
}
