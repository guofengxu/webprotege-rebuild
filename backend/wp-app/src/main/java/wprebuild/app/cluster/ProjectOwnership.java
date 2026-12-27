package wprebuild.app.cluster;

import java.time.Duration;
import java.util.Objects;
import java.util.OptionalLong;
import wprebuild.kernel.id.ProjectId;

/** Who currently holds a project's runtime (ADR-017). */
public interface ProjectOwnership {

    sealed interface Ownership permits Ownership.Owned, Ownership.OwnedElsewhere {

        record Owned(long epoch) implements Ownership {
            public Owned {
                if (epoch < 1) {
                    throw new IllegalArgumentException("epoch must be >= 1");
                }
            }
        }

        record OwnedElsewhere(String instanceId, String baseUrl, Duration retryAfter) implements Ownership {
            public OwnedElsewhere {
                Objects.requireNonNull(instanceId, "instance id");
                Objects.requireNonNull(retryAfter, "retry after");
                if (retryAfter.isNegative()) {
                    throw new IllegalArgumentException("retryAfter must not be negative");
                }
            }
        }
    }

    Ownership acquire(ProjectId projectId);

    /** Memory only: {@code HELD} and the local validity window has not ended. */
    OptionalLong heldEpoch(ProjectId projectId);

    void release(ProjectId projectId, long epoch);
}
