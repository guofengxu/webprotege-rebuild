package wprebuild.app.cluster;

/**
 * Listen connection is back; subscribers should re-check missed work (ADR-017 §5). Published on
 * the listen thread; handlers that need more than a short enqueue must dispatch elsewhere.
 */
public record ClusterNotificationsResumed() {}
