package wprebuild.app.ontology;

import java.util.List;
import java.util.Objects;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Checks edited Manchester text against the current Frame without writing a revision (BS-27).
 *
 * <p>GateGuard facts: called by CheckManchesterFrameHandler and ManchesterFrameController; Glob
 * found none; no data files; user asked {@code 完成P7-05-manchester-frame-read-api}.
 */
public record CheckManchesterFrame(
        ProjectId projectId,
        EntityType<?> entityType,
        IRI iri,
        String to,
        List<FreshEntityRequestBody> freshEntities,
        String lang)
        implements Command<CheckManchesterFrameResult> {

    public static final int MAX_TO_CHARS = 200_000;

    public CheckManchesterFrame {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(iri, "iri");
        if (!iri.isAbsolute()) {
            throw new IllegalArgumentException("IRI must be absolute");
        }
        if (to == null) {
            throw new IllegalArgumentException("to is required");
        }
        if (to.length() > MAX_TO_CHARS) {
            throw new IllegalArgumentException("to exceeds " + MAX_TO_CHARS + " characters");
        }
        if (freshEntities == null) {
            freshEntities = List.of();
        } else {
            for (FreshEntityRequestBody item : freshEntities) {
                if (item == null) {
                    throw new IllegalArgumentException("fresh entity is required");
                }
            }
            freshEntities = List.copyOf(freshEntities);
        }
        lang = lang == null ? "" : lang;
    }
}
