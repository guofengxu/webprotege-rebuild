package wprebuild.app.cluster;

import java.util.Objects;
import wprebuild.kernel.id.ProjectId;

/** This instance must drop the project's runtime (ADR-017). */
public record ProjectOwnershipLost(ProjectId projectId, Reason reason) {

    public enum Reason {
        RENEW_MISSING,
        LOCAL_EXPIRED,
        FENCED,
        DRAIN
    }

    public ProjectOwnershipLost {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(reason, "reason");
    }
}
