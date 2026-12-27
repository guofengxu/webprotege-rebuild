package wprebuild.app.revision;

import java.util.Objects;
import wprebuild.kernel.id.ProjectId;

/** This instance is not the lease holder for {@code projectId} (ADR-017 write fence). */
public final class ProjectFencedException extends RuntimeException {

    private final ProjectId projectId;

    public ProjectFencedException(ProjectId projectId) {
        super("project " + Objects.requireNonNull(projectId, "project id") + " is not held by this instance");
        this.projectId = projectId;
    }

    public ProjectId projectId() {
        return projectId;
    }
}
