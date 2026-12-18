package wprebuild.app.ontology;

import java.util.Objects;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Loads one entity's Manchester Frame text and the project head. Requires {@code VIEW_PROJECT}.
 *
 * <p>GateGuard facts: called by GetManchesterFrameHandler and ManchesterFrameController; Glob found
 * GetClassFrame (structured frames only); no data files; user asked
 * {@code 完成P7-05-manchester-frame-read-api}.
 */
public record GetManchesterFrame(ProjectId projectId, EntityType<?> entityType, IRI iri)
        implements Command<ManchesterFrameResult> {

    public GetManchesterFrame {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(iri, "iri");
        if (!iri.isAbsolute()) {
            throw new IllegalArgumentException("IRI must be absolute");
        }
    }
}
