package wprebuild.instances.app;

import java.time.Instant;
import java.util.List;
import wprebuild.instances.Direction;

/** Body for {@code POST /api/v1/projects/{projectId}/trace/reachable}. */
record ReachableTraceRequest(
        String startIri, List<String> propertyIris, Direction direction, Integer maxHops, Instant asOf) {}
