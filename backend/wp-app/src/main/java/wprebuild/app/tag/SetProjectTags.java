package wprebuild.app.tag;

import java.util.List;
import java.util.Objects;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Replaces the project tag catalogue. Requires {@code EDIT_PROJECT_TAGS}. Dropped tag ids are
 * stripped from every entity (BS-23). Does not write a revision.
 *
 * <p>GateGuard facts: executed by TagController and SetProjectTagsHandler; Glob found none; no data
 * files; user asked {@code 完成下一个任务卡}.
 */
public record SetProjectTags(ProjectId projectId, List<ProjectTagDraft> tags) implements Command<List<ProjectTag>> {

    public SetProjectTags {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(tags, "tags");
        tags = List.copyOf(tags);
    }
}
