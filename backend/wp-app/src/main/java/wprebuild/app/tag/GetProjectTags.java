package wprebuild.app.tag;

import java.util.List;
import java.util.Objects;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Lists the project tag catalogue. Requires {@code VIEW_PROJECT}.
 *
 * <p>GateGuard facts: executed by TagController and GetProjectTagsHandler; Glob found none; no data
 * files; user asked {@code 完成下一个任务卡}.
 */
public record GetProjectTags(ProjectId projectId) implements Command<List<ProjectTag>> {

    public GetProjectTags {
        Objects.requireNonNull(projectId, "project id");
    }
}
