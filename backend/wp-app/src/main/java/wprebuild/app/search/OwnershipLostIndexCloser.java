package wprebuild.app.search;

import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import wprebuild.app.cluster.ProjectOwnershipLost;

/**
 * Closes the Lucene handle when this instance loses a project; the directory stays (P10-02).
 *
 * <p>GateGuard facts: Spring {@code @EventListener} for {@code ProjectOwnershipLost};
 * OwnershipLostIndexCloserTest; Glob found none; no data files; user asked {@code 完成 P10-02}.
 */
@Component
public final class OwnershipLostIndexCloser {

    private static final Logger log = LoggerFactory.getLogger(OwnershipLostIndexCloser.class);

    private final ProjectSearchIndex index;

    public OwnershipLostIndexCloser(ProjectSearchIndex index) {
        this.index = Objects.requireNonNull(index, "index");
    }

    @EventListener
    void onOwnershipLost(ProjectOwnershipLost event) {
        Objects.requireNonNull(event, "event");
        try {
            index.close(event.projectId());
        } catch (RuntimeException failure) {
            log.warn("failed to close search index for {}", event.projectId(), failure);
        }
    }
}
