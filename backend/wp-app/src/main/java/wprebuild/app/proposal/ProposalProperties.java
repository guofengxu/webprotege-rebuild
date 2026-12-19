package wprebuild.app.proposal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code wp.mcp.proposals.*} settings (ADR-015). */
@ConfigurationProperties(prefix = "wp.mcp.proposals")
public record ProposalProperties(@DefaultValue("24h") Duration ttl) {

    public ProposalProperties {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("wp.mcp.proposals.ttl must be positive");
        }
    }
}
