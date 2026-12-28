package wprebuild.app.cluster;

import java.util.Objects;

/**
 * A cluster notification from another instance (ADR-017 §5). Published on the listen thread;
 * handlers that need more than a short enqueue must dispatch elsewhere.
 */
public record ClusterMessageReceived(String type, String payload, String origin) {

    public ClusterMessageReceived {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(origin, "origin");
    }
}
