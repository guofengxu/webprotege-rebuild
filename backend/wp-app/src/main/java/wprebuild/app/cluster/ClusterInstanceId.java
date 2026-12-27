package wprebuild.app.cluster;

import java.net.InetAddress;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/** Process-unique instance id: hostname plus 8 hex characters (ADR-017). */
public record ClusterInstanceId(String value) {

    public ClusterInstanceId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("instance id must not be blank");
        }
    }

    static ClusterInstanceId generate() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception ignored) {
            host = "unknown";
        }
        String suffix = HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
        return new ClusterInstanceId(host + "-" + suffix);
    }

    @Override
    public String toString() {
        return value;
    }

    public static ClusterInstanceId of(String value) {
        return new ClusterInstanceId(Objects.requireNonNull(value, "instance id"));
    }
}
