package wprebuild.kernel.mansyntax;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLDeclarationAxiom;
import org.semanticweb.owlapi.model.OWLEntity;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.AxiomPlacement;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.change.RemoveAxiom;
import wprebuild.kernel.ontology.ProjectOntologies;
import wprebuild.kernel.runtime.ChangeContext;
import wprebuild.kernel.runtime.ChangeListGenerator;
import wprebuild.kernel.runtime.GeneratedChanges;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * Turns a Manchester from/to edit into axiom changes under the generation lock (BS-27, BS-28).
 */
public final class ManchesterFrameChangeGenerator implements ChangeListGenerator<OWLEntity> {

    private final ManchesterFrameEdit edit;

    private final ProjectRuntime runtime;

    private final OntologyKey targetOntology;

    private final ManchesterFrameRenderer renderer = new ManchesterFrameRenderer();

    private final ManchesterFrameParser parser = new ManchesterFrameParser();

    private String displayName;

    public ManchesterFrameChangeGenerator(
            ManchesterFrameEdit edit, ProjectRuntime runtime, OntologyKey targetOntology) {
        this.edit = Objects.requireNonNull(edit, "edit");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.targetOntology = Objects.requireNonNull(targetOntology, "target ontology");
    }

    @Override
    public GeneratedChanges<OWLEntity> generate(ChangeContext context) {
        Objects.requireNonNull(context, "context");
        ProjectOntologies ontologies = context.ontologies();
        DisplayNameView names = runtime.view(DisplayNameView.class);
        OWLEntity subject = edit.subject();
        displayName = names.displayName(subject);
        Set<OWLAxiom> current = withoutSubjectDeclaration(
                renderer.render(ontologies, names, subject).axioms(), subject);
        if (!sameAxioms(parseFrom(ontologies, names, subject), current)) {
            throw new ManchesterFrameChangedException();
        }
        ManchesterFrameParser.ParsedFrame parsedTo =
                parser.parse(edit.to(), subject, ontologies, names, edit.fresh(), edit.langTag());
        if (!parsedTo.foreign().isEmpty()) {
            OWLAxiom first = parsedTo.foreign().getFirst();
            throw new ManchesterForeignAxiomException(first, renderer.renderAxiom(first, names));
        }
        return new GeneratedChanges<>(diff(ontologies, current, parsedTo.axioms()), subject);
    }

    @Override
    public String describe(GeneratedChanges<OWLEntity> generated, List<OntologyChange> effective) {
        Objects.requireNonNull(generated, "generated changes");
        Objects.requireNonNull(effective, "effective changes");
        String base = "Edited description of " + Objects.requireNonNull(displayName, "display name") + ".";
        return edit.message()
                .filter(text -> !text.isEmpty())
                .map(text -> base + "\n" + text)
                .orElse(base);
    }

    private Set<OWLAxiom> parseFrom(ProjectOntologies ontologies, DisplayNameView names, OWLEntity subject) {
        try {
            return parser.parse(edit.from(), subject, ontologies, names, List.of(), edit.langTag())
                    .axioms();
        } catch (ManchesterSyntaxException ignored) {
            throw new ManchesterFrameChangedException();
        }
    }

    private List<OntologyChange> diff(ProjectOntologies ontologies, Set<OWLAxiom> before, Set<OWLAxiom> after) {
        LinkedHashSet<OWLAxiom> removed = new LinkedHashSet<>(before);
        removed.removeAll(after);
        LinkedHashSet<OWLAxiom> added = new LinkedHashSet<>(after);
        added.removeAll(before);
        List<OntologyKey> keys = ontologies.keys().stream()
                .sorted(Comparator.comparingInt(
                        key -> Integer.parseInt(key.value().substring(1))))
                .toList();
        List<OntologyChange> changes = new ArrayList<>();
        LinkedHashSet<OntologyKey> touched = new LinkedHashSet<>();
        for (OWLAxiom axiom : removed) {
            for (OntologyKey key : keys) {
                if (ontologies.containsAxiom(key, axiom)) {
                    changes.add(new RemoveAxiom(key, axiom));
                    touched.add(key);
                }
            }
        }
        if (added.isEmpty()) {
            return List.copyOf(changes);
        }
        OntologyKey destination = AxiomPlacement.destination(ontologies, before, touched, targetOntology);
        for (OWLAxiom axiom : added) {
            changes.add(new AddAxiom(destination, axiom));
        }
        return List.copyOf(changes);
    }

    static Set<OWLAxiom> withoutSubjectDeclaration(Set<OWLAxiom> axioms, OWLEntity subject) {
        Set<OWLAxiom> copy = new HashSet<>(axioms);
        copy.removeIf(axiom -> axiom instanceof OWLDeclarationAxiom declaration
                && declaration.getEntity().equals(subject));
        return Set.copyOf(copy);
    }

    static boolean sameAxioms(Set<OWLAxiom> left, Set<OWLAxiom> right) {
        return left.equals(right);
    }
}
