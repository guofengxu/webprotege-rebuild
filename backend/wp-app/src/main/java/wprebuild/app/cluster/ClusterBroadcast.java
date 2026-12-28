package wprebuild.app.cluster;

/** Cross-instance short messages (ADR-017 §5). */
public interface ClusterBroadcast {

    /**
     * Broadcasts {@code type} and {@code payload} to every instance listening on {@code wp_cluster}.
     *
     * @throws IllegalArgumentException if the encoded JSON exceeds 7000 bytes
     */
    void publish(String type, String payload);
}
