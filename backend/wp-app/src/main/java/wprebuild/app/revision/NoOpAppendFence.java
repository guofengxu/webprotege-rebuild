package wprebuild.app.revision;

import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import wprebuild.kernel.id.ProjectId;

/** Single-instance default: no SQL (ADR-017). */
@Component
@ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "false", matchIfMissing = true)
class NoOpAppendFence implements AppendFence {

    @Override
    public void check(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
    }
}
