package wprebuild.app.cluster;

import java.util.Objects;
import java.util.OptionalLong;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import wprebuild.kernel.id.ProjectId;

/** Single-instance ownership: always held, never touches the database. */
@Component
@ConditionalOnProperty(prefix = "wp.cluster", name = "enabled", havingValue = "false", matchIfMissing = true)
public final class LocalProjectOwnership implements ProjectOwnership {

    @Override
    public Ownership acquire(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        return new Ownership.Owned(1);
    }

    @Override
    public OptionalLong heldEpoch(ProjectId projectId) {
        Objects.requireNonNull(projectId, "project id");
        return OptionalLong.of(1);
    }

    @Override
    public void release(ProjectId projectId, long epoch) {
        Objects.requireNonNull(projectId, "project id");
        if (epoch < 1) {
            throw new IllegalArgumentException("epoch must be >= 1");
        }
    }
}
