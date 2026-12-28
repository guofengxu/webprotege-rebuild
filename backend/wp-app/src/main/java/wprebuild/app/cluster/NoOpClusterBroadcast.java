package wprebuild.app.cluster;

import java.util.Objects;

/** Single-instance default: {@code publish} is a no-op. */
final class NoOpClusterBroadcast implements ClusterBroadcast {

    @Override
    public void publish(String type, String payload) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(payload, "payload");
    }
}
