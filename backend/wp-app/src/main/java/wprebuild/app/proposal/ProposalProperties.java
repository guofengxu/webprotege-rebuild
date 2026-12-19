package wprebuild.app.proposal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code wp.mcp.proposals.*} settings (ADR-015). */
@ConfigurationProperties(prefix = "wp.mcp.proposals")
public record ProposalProperties(
        @DefaultValue("24h") Duration ttl,
        @DefaultValue("15m") Duration executingTimeout,
        @DefaultValue("30") int ratePerMinute,
        @DefaultValue("50") int maxPending,
        @DefaultValue("65536") int maxArgumentBytes) {

    public ProposalProperties {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("wp.mcp.proposals.ttl must be positive");
        }
        if (executingTimeout == null || executingTimeout.isNegative() || executingTimeout.isZero()) {
            throw new IllegalArgumentException("wp.mcp.proposals.executing-timeout must be positive");
        }
        if (ratePerMinute < 1) {
            throw new IllegalArgumentException("wp.mcp.proposals.rate-per-minute must be at least 1");
        }
        if (maxPending < 1) {
            throw new IllegalArgumentException("wp.mcp.proposals.max-pending must be at least 1");
        }
        if (maxArgumentBytes < 1) {
            throw new IllegalArgumentException("wp.mcp.proposals.max-argument-bytes must be at least 1");
        }
    }
}
