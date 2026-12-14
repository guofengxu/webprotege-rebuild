package wprebuild.kernel.mansyntax;

import static org.assertj.core.api.Assertions.assertThat;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.DATA;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.add;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.cls;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.declaration;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.emptyProject;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.label;
import static wprebuild.kernel.mansyntax.ManchesterFrameHarness.names;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDeclarationAxiom;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.ontology.MutableProjectOntologies;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * BS-25. parse(T(s)) without the subject's declaration equals the rendered Frame axiom set.
 */
class BS25_ManchesterRoundTripPropertyTest {

    private static final OWLClass SUBJECT = cls("Subject");

    private static final OWLClass REL_A = cls("RelA");

    private static final OWLClass REL_B = cls("RelB");

    private static final OWLClass TWIN = cls("Twin");

    private static final List<String> DISPLAY_NAMES = List.of(
            "Tray",
            "Alpha one",
            "O'Brien",
            "say \"hi\"",
            "Class",
            "cLaSs",
            "SubClassOf:",
            "Tray:1",
            "Tray#1",
            "1Tray",
            "-Tray",
            "owl:Thing",
            "Box");

    private static final List<Shape> SHAPES = List.of(Shape.values());

    private final ManchesterFrameRenderer renderer = new ManchesterFrameRenderer();

    private final ManchesterFrameParser parser = new ManchesterFrameParser();

    @Property(tries = 200)
    void parse_of_rendered_text_matches_frame_axioms(@ForAll("cases") Case sample) {
        MutableProjectOntologies ontologies = emptyProject();
        ontologies.apply(project(sample));
        DisplayNameView view = names(ontologies);

        ManchesterFrameRenderer.RenderedFrame rendered = renderer.render(ontologies, view, SUBJECT);
        ManchesterFrameParser.ParsedFrame parsed =
                parser.parse(rendered.text(), SUBJECT, ontologies, view, List.of(), "");

        assertThat(parsed.axioms()).isEqualTo(withoutSubjectDeclaration(rendered.axioms()));
        assertThat(parsed.axioms()).noneMatch(BS25_ManchesterRoundTripPropertyTest::isSubjectDeclaration);
    }

    @Provide
    Arbitrary<Case> cases() {
        return Arbitraries.of(DISPLAY_NAMES.toArray(String[]::new))
                .flatMap(name -> Arbitraries.of(SHAPES.toArray(Shape[]::new))
                        .map(shape -> new Case(name, shape, "Box".equals(name))));
    }

    private static List<OntologyChange> project(Case sample) {
        List<OntologyChange> changes = new ArrayList<>();
        changes.add(add(declaration(SUBJECT)));
        changes.add(add(declaration(REL_A)));
        changes.add(add(declaration(REL_B)));
        changes.add(add(label(SUBJECT, sample.displayName())));
        changes.add(add(label(REL_A, "RelA")));
        changes.add(add(label(REL_B, "RelB")));
        if (sample.duplicateName()) {
            changes.add(add(declaration(TWIN)));
            changes.add(add(label(TWIN, sample.displayName())));
        }
        changes.add(add(sample.shape().axiom()));
        return changes;
    }

    private static Set<OWLAxiom> withoutSubjectDeclaration(Set<OWLAxiom> axioms) {
        Set<OWLAxiom> copy = new HashSet<>(axioms);
        copy.removeIf(BS25_ManchesterRoundTripPropertyTest::isSubjectDeclaration);
        return Set.copyOf(copy);
    }

    private static boolean isSubjectDeclaration(OWLAxiom axiom) {
        return axiom instanceof OWLDeclarationAxiom declaration
                && declaration.getEntity().equals(SUBJECT);
    }

    enum Shape {
        SUBCLASS {
            @Override
            OWLAxiom axiom() {
                return DATA.getOWLSubClassOfAxiom(SUBJECT, REL_A);
            }
        },
        EQUIVALENT_LEFT {
            @Override
            OWLAxiom axiom() {
                return DATA.getOWLEquivalentClassesAxiom(SUBJECT, REL_A);
            }
        },
        EQUIVALENT_RIGHT {
            @Override
            OWLAxiom axiom() {
                return DATA.getOWLEquivalentClassesAxiom(REL_A, SUBJECT);
            }
        },
        EQUIVALENT_MIDDLE {
            @Override
            OWLAxiom axiom() {
                return DATA.getOWLEquivalentClassesAxiom(REL_A, SUBJECT, REL_B);
            }
        },
        DISJOINT_LEFT {
            @Override
            OWLAxiom axiom() {
                return DATA.getOWLDisjointClassesAxiom(SUBJECT, REL_A);
            }
        },
        DISJOINT_RIGHT {
            @Override
            OWLAxiom axiom() {
                return DATA.getOWLDisjointClassesAxiom(REL_A, SUBJECT);
            }
        },
        DISJOINT_UNION_HEAD {
            @Override
            OWLAxiom axiom() {
                return DATA.getOWLDisjointUnionAxiom(SUBJECT, Set.of(REL_A, REL_B));
            }
        },
        DISJOINT_UNION_OPERAND {
            @Override
            OWLAxiom axiom() {
                return DATA.getOWLDisjointUnionAxiom(REL_A, Set.of(SUBJECT, REL_B));
            }
        };

        abstract OWLAxiom axiom();
    }

    record Case(String displayName, Shape shape, boolean duplicateName) {}
}
