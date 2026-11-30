package wprebuild.app.discussion;

import java.util.List;
import java.util.Objects;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Lists discussion threads for one OWL entity. Requires {@code VIEW_OBJECT_COMMENT}.
 *
 * <p>GateGuard facts: called by DiscussionController and GetEntityDiscussionThreadsHandler; Glob
 * found none; no data files; user asked 完成下一个任务卡.
 */
public record GetEntityDiscussionThreads(ProjectId projectId, String entityIri, String entityType)
        implements Command<List<DiscussionThread>> {

    public GetEntityDiscussionThreads {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (entityType.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
    }
}
