package wprebuild.app.integration;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code wp.mail.*} settings for enqueue (P6-83) and SMTP dispatch (P6-87). Password is never
 * included in {@link #toString()}.
 */
@ConfigurationProperties(prefix = "wp.mail")
public record MailProperties(
        @DefaultValue("false") boolean enabled,
        String host,
        @DefaultValue("587") int port,
        String username,
        String password,
        @DefaultValue("true") boolean starttls,
        String from,
        String linkBaseUrl,
        @DefaultValue("1s") Duration pollInterval,
        @DefaultValue("60s") Duration lease,
        @DefaultValue("8") int maxAttempts,
        Backoff backoff) {

    public MailProperties {
        host = blankToNull(host);
        username = blankToNull(username);
        password = blankToNull(password);
        from = blankToNull(from);
        linkBaseUrl = stripTrailingSlashes(blankToNull(linkBaseUrl));
        pollInterval = Objects.requireNonNullElse(pollInterval, Duration.ofSeconds(1));
        lease = Objects.requireNonNullElse(lease, Duration.ofSeconds(60));
        backoff = backoff == null ? new Backoff(null, null) : backoff;
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("wp.mail.port must be between 1 and 65535");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("wp.mail.max-attempts must be positive");
        }
        if (pollInterval.isNegative() || pollInterval.isZero()) {
            throw new IllegalArgumentException("wp.mail.poll-interval must be positive");
        }
        if (lease.isNegative() || lease.isZero()) {
            throw new IllegalArgumentException("wp.mail.lease must be positive");
        }
    }

    /** P6-83 enqueue-only construction; dispatcher fields take SMTP defaults. */
    public static MailProperties enqueueOnly(boolean enabled, String host, String from, String linkBaseUrl) {
        return new MailProperties(
                enabled,
                host,
                587,
                null,
                null,
                true,
                from,
                linkBaseUrl,
                Duration.ofSeconds(1),
                Duration.ofSeconds(60),
                8,
                new Backoff(Duration.ofSeconds(1), Duration.ofHours(1)));
    }

    /** True when enqueue should register {@code PENDING} rather than {@code SKIPPED}. */
    public boolean smtpConfigured() {
        return enabled && host != null;
    }

    @Override
    public String toString() {
        return "MailProperties[enabled="
                + enabled
                + ", host="
                + host
                + ", port="
                + port
                + ", username="
                + username
                + ", password="
                + (password == null ? "null" : "****")
                + ", starttls="
                + starttls
                + ", from="
                + from
                + ", linkBaseUrl="
                + linkBaseUrl
                + ", pollInterval="
                + pollInterval
                + ", lease="
                + lease
                + ", maxAttempts="
                + maxAttempts
                + ", backoff="
                + backoff
                + "]";
    }

    public record Backoff(
            @DefaultValue("1s") Duration initial,
            @DefaultValue("1h") Duration max) {
        public Backoff {
            initial = Objects.requireNonNullElse(initial, Duration.ofSeconds(1));
            max = Objects.requireNonNullElse(max, Duration.ofHours(1));
            if (initial.isNegative() || initial.isZero()) {
                throw new IllegalArgumentException("wp.mail.backoff.initial must be positive");
            }
            if (max.isNegative() || max.isZero()) {
                throw new IllegalArgumentException("wp.mail.backoff.max must be positive");
            }
        }
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String stripTrailingSlashes(String value) {
        if (value == null) {
            return null;
        }
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return end == 0 ? null : value.substring(0, end);
    }
}
