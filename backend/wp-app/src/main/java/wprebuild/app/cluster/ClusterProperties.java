package wprebuild.app.cluster;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code wp.cluster.*} (ADR-017 §9). Defaults live here; {@code application.yaml} is unchanged. */
@ConfigurationProperties(prefix = "wp.cluster")
public record ClusterProperties(
        @DefaultValue("false") boolean enabled,
        String advertisedUrl,
        @DefaultValue("30s") Duration leaseTtl,
        @DefaultValue("10s") Duration renewInterval,
        @DefaultValue("5s") Duration fenceMargin,
        @DefaultValue("5s") Duration drainDelay,
        @DefaultValue("2s") Duration forwardConnectTimeout,
        @DefaultValue("120s") Duration forwardResponseTimeout,
        @DefaultValue("60s") Duration streamIdleTimeout) {

    public ClusterProperties {
        Objects.requireNonNull(leaseTtl, "leaseTtl");
        Objects.requireNonNull(renewInterval, "renewInterval");
        Objects.requireNonNull(fenceMargin, "fenceMargin");
        Objects.requireNonNull(drainDelay, "drainDelay");
        Objects.requireNonNull(forwardConnectTimeout, "forwardConnectTimeout");
        Objects.requireNonNull(forwardResponseTimeout, "forwardResponseTimeout");
        Objects.requireNonNull(streamIdleTimeout, "streamIdleTimeout");
        requirePositive(leaseTtl, "wp.cluster.lease-ttl");
        requirePositive(renewInterval, "wp.cluster.renew-interval");
        requirePositive(fenceMargin, "wp.cluster.fence-margin");
        requirePositive(drainDelay, "wp.cluster.drain-delay");
        requirePositive(forwardConnectTimeout, "wp.cluster.forward-connect-timeout");
        requirePositive(forwardResponseTimeout, "wp.cluster.forward-response-timeout");
        requirePositive(streamIdleTimeout, "wp.cluster.stream-idle-timeout");
        if (enabled) {
            if (advertisedUrl == null || advertisedUrl.isBlank()) {
                throw new IllegalArgumentException("wp.cluster.advertised-url is required when clustering is enabled");
            }
            try {
                URI.create(advertisedUrl);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("wp.cluster.advertised-url is not a URI: " + advertisedUrl, ex);
            }
            Duration local = leaseTtl.minus(fenceMargin);
            if (!renewInterval.multipliedBy(2).minus(local).isNegative()) {
                throw new IllegalArgumentException("wp.cluster.renew-interval × 2 must be < lease-ttl − fence-margin");
            }
        }
    }

    Duration localValidity() {
        return leaseTtl.minus(fenceMargin);
    }

    private static void requirePositive(Duration value, String name) {
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
