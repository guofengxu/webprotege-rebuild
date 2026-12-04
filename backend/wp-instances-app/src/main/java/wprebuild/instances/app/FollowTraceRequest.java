package wprebuild.instances.app;

import java.time.Instant;
import java.util.List;
import wprebuild.instances.PathStep;

/** Body for {@code POST /api/v1/projects/{projectId}/trace/follow}. */
record FollowTraceRequest(String startIri, List<PathStep> path, Instant asOf) {}
