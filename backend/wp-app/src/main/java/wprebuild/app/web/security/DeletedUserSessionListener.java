package wprebuild.app.web.security;

import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import wprebuild.app.access.UserDeleted;

/**
 * Deletes every JDBC session for a soft-deleted user so the next request on any instance is
 * unauthenticated, and records the deleted flag in the per-process cache (P10-05 / P6-52).
 */
public class DeletedUserSessionListener {

    private static final Logger log = LoggerFactory.getLogger(DeletedUserSessionListener.class);

    private final FindByIndexNameSessionRepository<? extends Session> sessions;

    private final DeletedAccountFilter deletedAccounts;

    public DeletedUserSessionListener(
            FindByIndexNameSessionRepository<? extends Session> sessions, DeletedAccountFilter deletedAccounts) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.deletedAccounts = Objects.requireNonNull(deletedAccounts, "deleted accounts");
    }

    @EventListener
    public void onUserDeleted(UserDeleted event) {
        Objects.requireNonNull(event, "event");
        String userId = event.userId().value();
        Map<String, ? extends Session> found = sessions.findByPrincipalName(userId);
        int deleted = 0;
        for (Session session : found.values()) {
            String sessionId = session.getId();
            try {
                sessions.deleteById(sessionId);
                deleted++;
            } catch (RuntimeException ex) {
                log.error("failed to delete session {} for deleted user {}", sessionId, userId, ex);
            }
        }
        deletedAccounts.markDeleted(event.userId());
        log.info("deleted {} session(s) for deleted user {}", deleted, userId);
    }
}
