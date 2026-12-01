package wprebuild.app.watch;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.semanticweb.owlapi.model.OWLEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import wprebuild.app.access.AccessService;
import wprebuild.app.access.Action;
import wprebuild.app.access.UserAccount;
import wprebuild.app.access.UserService;
import wprebuild.app.bus.ProjectExistenceCheck;
import wprebuild.app.bus.ProjectExistenceCheck.ProjectState;
import wprebuild.app.integration.MailEnqueue;
import wprebuild.app.integration.MailProperties;
import wprebuild.app.ontology.ProjectHandle;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.app.project.ProjectDetails;
import wprebuild.app.project.ProjectRepository;
import wprebuild.app.revision.OutboxConsumer;
import wprebuild.app.revision.OutboxMessage;
import wprebuild.app.revision.OutboxRetryLater;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.revision.Revision;
import wprebuild.kernel.revision.RevisionLog;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * Registers one watch-change mail per recipient after {@code REVISION_COMMITTED} (BS-22 / P6-88).
 *
 * <p>Does not take the generation or write lock. Matching runs under the project read lock; mail
 * enqueue joins the relay transaction.
 */
@Component
public class WatchNotificationOutboxConsumer implements OutboxConsumer {

    static final String CONSUMER_NAME = "watch-mail";

    private static final String REVISION_COMMITTED = "REVISION_COMMITTED";

    private static final Logger log = LoggerFactory.getLogger(WatchNotificationOutboxConsumer.class);

    private final WatchRepository watches;

    private final WatchMatcher matcher;

    private final RevisionLog revisionLog;

    private final ProjectRuntimeRegistry registry;

    private final ProjectExistenceCheck existence;

    private final ProjectRepository projects;

    private final AccessService access;

    private final UserService users;

    private final MailEnqueue mail;

    private final MailProperties mailProperties;

    private final WatchProperties watchProperties;

    public WatchNotificationOutboxConsumer(
            WatchRepository watches,
            WatchMatcher matcher,
            RevisionLog revisionLog,
            ProjectRuntimeRegistry registry,
            ProjectExistenceCheck existence,
            ProjectRepository projects,
            AccessService access,
            UserService users,
            MailEnqueue mail,
            MailProperties mailProperties,
            WatchProperties watchProperties) {
        this.watches = Objects.requireNonNull(watches, "watches");
        this.matcher = Objects.requireNonNull(matcher, "matcher");
        this.revisionLog = Objects.requireNonNull(revisionLog, "revision log");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.existence = Objects.requireNonNull(existence, "existence");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.access = Objects.requireNonNull(access, "access");
        this.users = Objects.requireNonNull(users, "users");
        this.mail = Objects.requireNonNull(mail, "mail");
        this.mailProperties = Objects.requireNonNull(mailProperties, "mail properties");
        this.watchProperties = Objects.requireNonNull(watchProperties, "watch properties");
    }

    @Override
    public String name() {
        return CONSUMER_NAME;
    }

    @Override
    public StartPosition startFrom() {
        return StartPosition.LATEST;
    }

    @Override
    public long accept(List<OutboxMessage> batch) {
        Objects.requireNonNull(batch, "batch");
        if (batch.isEmpty()) {
            throw new IllegalArgumentException("outbox batch must not be empty");
        }
        Long lastAck = null;
        for (OutboxMessage message : batch) {
            try {
                process(message);
            } catch (ModelLag ex) {
                if (lastAck == null) {
                    throw new OutboxRetryLater(ex.getMessage(), ex);
                }
                return lastAck;
            }
            lastAck = message.id();
        }
        return lastAck;
    }

    private void process(OutboxMessage message) {
        if (!REVISION_COMMITTED.equals(message.type())) {
            return;
        }
        ProjectId projectId = message.projectId();
        ProjectState state = existence.state(projectId);
        if (state == ProjectState.MISSING || state == ProjectState.TRASHED) {
            return;
        }
        List<EntityWatch> projectWatches = watches.listByProject(projectId);
        if (projectWatches.isEmpty()) {
            return;
        }
        long revNo = message.revNo();
        Revision revision = readRevision(projectId, revNo);
        ProjectHandle handle = registry.get(projectId);
        Matched matched = handle.gate().read(() -> matchUnderLock(projectId, handle, revision, projectWatches, revNo));
        enqueueMails(message, matched);
    }

    private Revision readRevision(ProjectId projectId, long revNo) {
        RevisionNumber number = RevisionNumber.of(revNo);
        try (Stream<Revision> stream = revisionLog.read(projectId, number, number)) {
            return stream.findFirst()
                    .orElseThrow(() -> new IllegalStateException("missing revision " + revNo + " for " + projectId));
        }
    }

    private Matched matchUnderLock(
            ProjectId projectId,
            ProjectHandle handle,
            Revision revision,
            List<EntityWatch> projectWatches,
            long revNo) {
        ProjectRuntime runtime = handle.runtime();
        if (runtime.isCorrupted()) {
            throw new IllegalStateException("project runtime is corrupted: " + projectId);
        }
        if (runtime.head().value() < revNo) {
            throw new ModelLag(
                    "watch-mail waiting for runtime head " + runtime.head().value() + " to reach " + revNo);
        }
        List<OWLEntity> subjects = WatchSubjects.of(revision.changes(), runtime.ontologies());
        boolean directOnly = subjects.size() > watchProperties.maxSubjectsPerRevision();
        if (directOnly) {
            log.warn(
                    "watch matching skipped ancestor expansion for project {} revision {}: {} subjects (max {})",
                    projectId,
                    revNo,
                    subjects.size(),
                    watchProperties.maxSubjectsPerRevision());
        }
        Map<UserId, List<OWLEntity>> hits = matcher.match(subjects, projectWatches, runtime, directOnly);
        DisplayNameView names = runtime.view(DisplayNameView.class);
        Map<UserId, List<WatchNotificationMail.Hit>> copied = new LinkedHashMap<>();
        hits.forEach((user, entities) -> copied.put(user, copyHits(entities, names)));
        return new Matched(revision.user(), Map.copyOf(copied));
    }

    private static List<WatchNotificationMail.Hit> copyHits(List<OWLEntity> entities, DisplayNameView names) {
        List<WatchNotificationMail.Hit> hits = new ArrayList<>(entities.size());
        for (OWLEntity entity : entities) {
            hits.add(new WatchNotificationMail.Hit(entity, names.displayName(entity)));
        }
        return List.copyOf(hits);
    }

    private void enqueueMails(OutboxMessage message, Matched matched) {
        if (matched.hits().isEmpty()) {
            return;
        }
        ProjectId projectId = message.projectId();
        String projectName =
                projects.find(projectId).map(ProjectDetails::displayName).orElse(projectId.toString());
        String authorName = users.findById(matched.author())
                .map(UserAccount::displayName)
                .orElse(matched.author().value());
        for (Map.Entry<UserId, List<WatchNotificationMail.Hit>> entry :
                matched.hits().entrySet()) {
            UserId userId = entry.getKey();
            if (userId.equals(matched.author())) {
                continue;
            }
            if (!access.can(userId, projectId, Action.VIEW_PROJECT)) {
                continue;
            }
            Optional<UserAccount> account = users.findById(userId);
            if (account.isEmpty() || account.get().deleted()) {
                continue;
            }
            String email = account.get().email();
            if (email == null || email.indexOf('\r') >= 0 || email.indexOf('\n') >= 0) {
                continue;
            }
            WatchNotificationMail.Draft draft = WatchNotificationMail.compose(
                    projectName, authorName, entry.getValue(), projectId, mailProperties.linkBaseUrl());
            mail.enqueue("watch-mail:" + message.id() + ":" + userId.value(), email, draft.subject(), draft.bodyHtml());
        }
    }

    private record Matched(UserId author, Map<UserId, List<WatchNotificationMail.Hit>> hits) {}

    /** Runtime head has not reached this revision yet (BS-22). */
    private static final class ModelLag extends RuntimeException {

        private ModelLag(String message) {
            super(message);
        }
    }
}
