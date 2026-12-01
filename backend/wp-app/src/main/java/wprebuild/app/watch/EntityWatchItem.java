package wprebuild.app.watch;

import java.util.Objects;

/**
 * One watch as returned to the current user, including the display name for P6-89.
 *
 * <p>GateGuard facts: returned by Get/Set/List handlers; mapped by WatchController; Glob found
 * none; no data files; user asked {@code 完成下一个任务卡}.
 */
public record EntityWatchItem(String entityIri, String entityType, WatchType watchType, String displayName) {

    public EntityWatchItem {
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(entityType, "entity type");
        Objects.requireNonNull(displayName, "display name");
        if (entityIri.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        if (entityType.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
    }
}
