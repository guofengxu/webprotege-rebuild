package wprebuild.instances.app;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import wprebuild.instances.InstanceRecord;
import wprebuild.instances.InstanceStore;
import wprebuild.instances.PathStep;
import wprebuild.instances.TraceQueries;

/**
 * Point-in-time instance lookup and bounded traces. Queries are read-only; {@code projectId} must
 * match the configured single tenant.
 */
@Service
class InstancesReadService {

    private final InstancesProperties properties;
    private final InstanceStore store;
    private final TraceQueries traces;

    InstancesReadService(InstancesProperties properties, InstanceStore store, TraceQueries traces) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.store = Objects.requireNonNull(store, "store");
        this.traces = Objects.requireNonNull(traces, "traces");
    }

    InstanceRecord find(UUID projectId, String iri, Instant asOf) {
        requireTenant(projectId);
        String instanceIri = requireText(iri, "iri");
        Objects.requireNonNull(asOf, "asOf");
        return store.find(instanceIri, asOf).orElseThrow(() -> new InstanceNotFoundException(instanceIri));
    }

    ReachableTraceResponse reachable(UUID projectId, ReachableTraceRequest request) {
        requireTenant(projectId);
        Objects.requireNonNull(request, "request");
        String startIri = requireText(request.startIri(), "startIri");
        if (request.propertyIris() == null) {
            throw new IllegalArgumentException("propertyIris is required");
        }
        if (request.propertyIris().contains(null)) {
            throw new IllegalArgumentException("propertyIris must not contain null");
        }
        if (request.direction() == null) {
            throw new IllegalArgumentException("direction is required");
        }
        if (request.maxHops() == null) {
            throw new IllegalArgumentException("maxHops is required");
        }
        if (request.asOf() == null) {
            throw new IllegalArgumentException("asOf is required");
        }
        int maxHops = request.maxHops();
        if (maxHops < 1) {
            throw new IllegalArgumentException("maxHops must be >= 1");
        }
        if (maxHops > properties.maxTraceHops()) {
            throw new IllegalArgumentException("maxHops " + maxHops + " exceeds max " + properties.maxTraceHops());
        }
        List<String> iris = traces.reachable(
                startIri, Set.copyOf(request.propertyIris()), request.direction(), maxHops, request.asOf());
        return new ReachableTraceResponse(iris);
    }

    FollowTraceResponse follow(UUID projectId, FollowTraceRequest request) {
        requireTenant(projectId);
        Objects.requireNonNull(request, "request");
        String startIri = requireText(request.startIri(), "startIri");
        if (request.path() == null) {
            throw new IllegalArgumentException("path is required");
        }
        if (request.path().contains(null)) {
            throw new IllegalArgumentException("path must not contain null");
        }
        if (request.asOf() == null) {
            throw new IllegalArgumentException("asOf is required");
        }
        if (request.path().size() > properties.maxTracePathLength()) {
            throw new IllegalArgumentException(
                    "path length " + request.path().size() + " exceeds max " + properties.maxTracePathLength());
        }
        List<PathStep> path = List.copyOf(request.path());
        return new FollowTraceResponse(traces.follow(startIri, path, request.asOf()));
    }

    private void requireTenant(UUID projectId) {
        Objects.requireNonNull(projectId, "projectId");
        if (!properties.projectId().equals(projectId)) {
            throw new ProjectForbiddenException(projectId);
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }
}
