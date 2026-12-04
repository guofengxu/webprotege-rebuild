package wprebuild.instances.app;

import java.util.List;

/** Matching paths {@code [start, hop1, ...]} for a fixed property sequence. */
record FollowTraceResponse(List<List<String>> paths) {}
