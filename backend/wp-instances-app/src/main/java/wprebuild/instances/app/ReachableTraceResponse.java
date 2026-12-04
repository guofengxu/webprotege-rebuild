package wprebuild.instances.app;

import java.util.List;

/** Distinct IRIs reachable within the requested hop bound. */
record ReachableTraceResponse(List<String> iris) {}
