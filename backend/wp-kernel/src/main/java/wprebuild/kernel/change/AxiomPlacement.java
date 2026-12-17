package wprebuild.kernel.change;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.semanticweb.owlapi.model.OWLAxiom;
import wprebuild.kernel.ontology.ProjectOntologies;

/**
 * Chooses one ontology for newly added Frame axioms (BS-27).
 *
 * <p>Ontology keys are ordered by the numeric part of {@code oN} ({@code o10} after {@code o2}).
 */
public final class AxiomPlacement {

    private AxiomPlacement() {}

    /**
     * Destination for every added axiom of one Frame edit.
     *
     * @param frameAxioms axioms currently in the Frame ({@code F_cur})
     * @param touchedByRemoval ontologies a removal in this edit actually hit
     */
    public static OntologyKey destination(
            ProjectOntologies ontologies,
            Set<OWLAxiom> frameAxioms,
            Set<OntologyKey> touchedByRemoval,
            OntologyKey targetOntology) {
        Objects.requireNonNull(ontologies, "ontologies");
        Objects.requireNonNull(frameAxioms, "frame axioms");
        frameAxioms.forEach(axiom -> Objects.requireNonNull(axiom, "frame axiom"));
        Objects.requireNonNull(touchedByRemoval, "touched ontologies");
        touchedByRemoval.forEach(key -> Objects.requireNonNull(key, "touched ontology"));
        Objects.requireNonNull(targetOntology, "target ontology");
        if (touchedByRemoval.size() == 1) {
            return touchedByRemoval.iterator().next();
        }
        List<OntologyKey> keys = keys(ontologies);
        for (OntologyKey key : keys) {
            if (containsAny(ontologies, key, frameAxioms)) {
                return key;
            }
        }
        if (keys.contains(targetOntology)) {
            return targetOntology;
        }
        if (keys.isEmpty()) {
            throw new IllegalStateException("project has no ontology");
        }
        return keys.getFirst();
    }

    private static boolean containsAny(ProjectOntologies ontologies, OntologyKey key, Set<OWLAxiom> frameAxioms) {
        for (OWLAxiom axiom : frameAxioms) {
            if (ontologies.containsAxiom(key, axiom)) {
                return true;
            }
        }
        List<OWLAxiom> stored = ontologies.axioms(key).toList();
        for (OWLAxiom axiom : frameAxioms) {
            for (OWLAxiom candidate : stored) {
                if (candidate.equalsIgnoreAnnotations(axiom)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<OntologyKey> keys(ProjectOntologies ontologies) {
        return ontologies.keys().stream()
                .sorted(Comparator.comparingInt(
                        key -> Integer.parseInt(key.value().substring(1))))
                .toList();
    }
}
