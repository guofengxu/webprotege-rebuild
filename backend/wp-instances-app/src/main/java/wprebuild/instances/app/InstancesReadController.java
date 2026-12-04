package wprebuild.instances.app;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import wprebuild.instances.InstanceRecord;

/**
 * Read APIs (P6-60): point-in-time instance lookup and bounded multi-hop traces.
 *
 * <p>{@code iri} is a query parameter, not a path segment: OWL IRIs contain {@code /} and often
 * {@code #}, which HTTP clients and Tomcat cannot round-trip in an origin-form path.
 */
@RestController
class InstancesReadController {

    private final InstancesReadService reads;

    InstancesReadController(InstancesReadService reads) {
        this.reads = Objects.requireNonNull(reads, "reads");
    }

    @GetMapping("/api/v1/projects/{projectId}/instances")
    ResponseEntity<InstanceRecord> get(
            @PathVariable UUID projectId, @RequestParam String iri, @RequestParam Instant asOf) {
        return ResponseEntity.ok(reads.find(projectId, iri, asOf));
    }

    @PostMapping("/api/v1/projects/{projectId}/trace/reachable")
    ResponseEntity<ReachableTraceResponse> reachable(
            @PathVariable UUID projectId, @RequestBody ReachableTraceRequest request) {
        return ResponseEntity.ok(reads.reachable(projectId, request));
    }

    @PostMapping("/api/v1/projects/{projectId}/trace/follow")
    ResponseEntity<FollowTraceResponse> follow(@PathVariable UUID projectId, @RequestBody FollowTraceRequest request) {
        return ResponseEntity.ok(reads.follow(projectId, request));
    }
}
