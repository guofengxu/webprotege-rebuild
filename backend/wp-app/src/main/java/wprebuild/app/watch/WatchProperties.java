package wprebuild.app.watch;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code wp.watch.*} settings for watch-mail matching (P6-88 / BS-22). */
@ConfigurationProperties(prefix = "wp.watch")
public record WatchProperties(@DefaultValue("5000") int maxSubjectsPerRevision) {

    public WatchProperties {
        if (maxSubjectsPerRevision < 1) {
            throw new IllegalArgumentException("wp.watch.max-subjects-per-revision must be positive");
        }
    }
}
