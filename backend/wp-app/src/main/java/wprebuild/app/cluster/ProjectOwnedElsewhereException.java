package wprebuild.app.cluster;

import java.time.Duration;
import java.util.Objects;
import wprebuild.kernel.id.ProjectId;

/** Another instance holds the project. Mapped to 503 {@code PROJECT_OWNED_ELSEWHERE}. */
public final class ProjectOwnedElsewhereException extends RuntimeException {

    public static final String CODE = "PROJECT_OWNED_ELSEWHERE";

    private final ProjectId projectId;
    private final String instanceId;
    private final String baseUrl;
    private final Duration retryAfter;

    public ProjectOwnedElsewhereException(ProjectId projectId, String instanceId, String baseUrl, Duration retryAfter) {
        super("project " + Objects.requireNonNull(projectId, "project id") + " is held by " + instanceId);
        this.projectId = projectId;
        this.instanceId = Objects.requireNonNull(instanceId, "instance id");
        this.baseUrl = baseUrl;
        this.retryAfter = Objects.requireNonNull(retryAfter, "retry after");
    }

    public ProjectId projectId() {
        return projectId;
    }

    public String instanceId() {
        return instanceId;
    }

    public String baseUrl() {
        return baseUrl;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
