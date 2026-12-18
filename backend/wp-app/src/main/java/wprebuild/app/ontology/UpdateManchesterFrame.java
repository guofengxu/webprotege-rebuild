package wprebuild.app.ontology;

import java.util.List;
import java.util.Objects;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Saves Manchester from/to text as one revision (BS-27, BS-28). Requires {@code EDIT_ONTOLOGY}.
 *
 * <p>GateGuard facts: dispatched by CommandBus from ManchesterFrameController.put; Glob found
 * UpdateClassFrame and CheckManchesterFrame; no data files; user asked
 * {@code 完成任务卡 P7-06-manchester-frame-save-api}.
 */
public record UpdateManchesterFrame(
        ProjectId projectId,
        EntityType<?> entityType,
        IRI iri,
        String from,
        String to,
        List<FreshEntityRequestBody> freshEntities,
        String message,
        String lang)
        implements Command<ManchesterFrameResult> {

    public static final int MAX_FRAME_CHARS = 200_000;

    public static final int MAX_MESSAGE_CHARS = 1_000;

    public UpdateManchesterFrame {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(iri, "iri");
        if (!iri.isAbsolute()) {
            throw new IllegalArgumentException("IRI must be absolute");
        }
        if (from == null) {
            throw new IllegalArgumentException("from is required");
        }
        if (from.length() > MAX_FRAME_CHARS) {
            throw new IllegalArgumentException("from exceeds " + MAX_FRAME_CHARS + " characters");
        }
        if (to == null) {
            throw new IllegalArgumentException("to is required");
        }
        if (to.length() > MAX_FRAME_CHARS) {
            throw new IllegalArgumentException("to exceeds " + MAX_FRAME_CHARS + " characters");
        }
        if (message != null && message.length() > MAX_MESSAGE_CHARS) {
            throw new IllegalArgumentException("message exceeds " + MAX_MESSAGE_CHARS + " characters");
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
