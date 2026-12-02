package wprebuild.app.tag;

import java.util.Objects;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Reads the explicit tags on one named entity. Requires {@code VIEW_PROJECT}. Criteria are not
 * evaluated (BS-23).
 *
 * <p>GateGuard facts: executed by TagController and GetEntityTagsHandler; Glob found none; no data
 * files; user asked {@code 完成下一个任务卡}.
 */
public record GetEntityTags(ProjectId projectId, String entityIri, String entityType)
        implements Command<EntityTagView> {

    public GetEntityTags {
        Objects.requireNonNull(projectId, "project id");
        TagEntities.parse(entityIri, entityType);
    }
}
