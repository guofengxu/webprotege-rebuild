package wprebuild.app.integration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code wp.mail.*} settings for enqueue (P6-83). SMTP port, credentials, poll and retry land in
 * P6-87.
 */
@ConfigurationProperties(prefix = "wp.mail")
public record MailProperties(@DefaultValue("false") boolean enabled, String host, String from, String linkBaseUrl) {

    public MailProperties {
        host = blankToNull(host);
        from = blankToNull(from);
        linkBaseUrl = stripTrailingSlashes(blankToNull(linkBaseUrl));
    }

    /** True when enqueue should register {@code PENDING} rather than {@code SKIPPED}. */
    public boolean smtpConfigured() {
        return enabled && host != null;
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
