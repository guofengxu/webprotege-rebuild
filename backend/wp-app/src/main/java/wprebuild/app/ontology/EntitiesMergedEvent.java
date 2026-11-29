package wprebuild.app.ontology;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import org.semanticweb.owlapi.model.IRI;
import wprebuild.app.ontology.dto.EntityRef;
import wprebuild.kernel.generator.MergedEntityTreatment;
import wprebuild.kernel.id.ProjectId;

/**
 * Published after a successful merge commit so other modules can compensate (BS-13 / P6-79).
 *
 * <p>ontology publishes; discussion listens — avoids ontology → discussion compile dependency.
 */
public record EntitiesMergedEvent(
        ProjectId projectId, Set<IRI> sources, EntityRef target, MergedEntityTreatment treatment) {

    public EntitiesMergedEvent {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(sources, "sources");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(treatment, "treatment");
        Set<IRI> copied = new LinkedHashSet<>();
        for (IRI source : sources) {
            copied.add(Objects.requireNonNull(source, "source"));
        }
        if (copied.isEmpty()) {
            throw new IllegalArgumentException("sources must not be empty");
        }
        sources = Set.copyOf(copied);
    }
}
