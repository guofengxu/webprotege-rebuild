package wprebuild.app.tag;

import java.util.List;
import java.util.Objects;
import wprebuild.kernel.id.ProjectId;

/**
 * Spring domain event after the project tag catalogue is replaced and actually changed (BS-24 /
 * P6-94). {@code events} translates this in P6-96; this card does not extend {@code ProjectEvent}.
 *
 * <p>GateGuard facts: called by SetProjectTagsHandler and TagApiTest.EventCapture; Glob found no
 * tag domain event; no data files; user asked {@code 完成下一个任务卡}.
 */
public record ProjectTagsChangedEvent(ProjectId projectId, List<ProjectTag> tags) {

    public ProjectTagsChangedEvent {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(tags, "tags");
        tags = List.copyOf(tags);
    }
}
