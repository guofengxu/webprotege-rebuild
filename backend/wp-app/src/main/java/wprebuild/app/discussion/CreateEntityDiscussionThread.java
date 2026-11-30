package wprebuild.app.discussion;

import java.util.List;
import java.util.Objects;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Creates an OPEN thread with a first comment. Requires {@code CREATE_OBJECT_COMMENT}.
 *
 * <p>GateGuard facts: called by DiscussionController and CreateEntityDiscussionThreadHandler; Glob
 * found none; no data files; user asked 完成下一个任务卡.
 */
public record CreateEntityDiscussionThread(ProjectId projectId, String entityIri, String entityType, String body)
        implements Command<List<DiscussionThread>> {

    public CreateEntityDiscussionThread {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(body, "body");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (entityType.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
    }
}
