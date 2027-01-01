package wprebuild.app.events;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongFunction;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAnnotationProperty;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLDataProperty;
import org.semanticweb.owlapi.model.OWLDatatype;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLNamedIndividual;
import org.semanticweb.owlapi.model.OWLObject;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import org.semanticweb.owlapi.util.AxiomSubjectProviderEx;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import wprebuild.app.access.RoleAssignmentsChanged;
import wprebuild.app.cluster.ProjectOwnedElsewhereException;
import wprebuild.app.discussion.CommentDeletedEvent;
import wprebuild.app.discussion.CommentPostedEvent;
import wprebuild.app.discussion.CommentUpdatedEvent;
import wprebuild.app.discussion.DiscussionThreadCreatedEvent;
import wprebuild.app.discussion.DiscussionThreadStatusChangedEvent;
import wprebuild.app.ontology.HierarchyKind;
import wprebuild.app.ontology.ProjectHandle;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.app.ontology.RevisionCommittedEvent;
import wprebuild.app.tag.EntityTagsChangedEvent;
import wprebuild.app.tag.ProjectTag;
import wprebuild.app.tag.ProjectTagsChangedEvent;
import wprebuild.app.tag.TagDomainEventsCommitted;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.hierarchy.AnnotationPropertyHierarchyView;
import wprebuild.kernel.hierarchy.ClassHierarchyView;
import wprebuild.kernel.hierarchy.DataPropertyHierarchyView;
import wprebuild.kernel.hierarchy.HierarchyDelta;
import wprebuild.kernel.hierarchy.HierarchyEdge;
import wprebuild.kernel.hierarchy.ObjectPropertyHierarchyView;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.ontology.ProjectOntologies;
import wprebuild.kernel.revision.Revision;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * Turns a committed revision into BS-11 events, discussion domain events into BS-20 project events,
 * and tag domain events into BS-24 project events.
 *
 * <p>The revision listener is synchronous, so it still runs inside the generation lock (P1-11).
 * View deltas are copied here, before the lock is released. Delivery to subscribers is asynchronous.
 * {@code @EventListener} is required for revisions: an after-commit listener would run after that
 * lock is gone. A silent revision emits only {@link ProjectChanged} (BS-11). Discussion and tag
 * listeners take the generation lock themselves and publish with the current head as {@code revNo}.
 *
 * <p>Create-thread fires {@link DiscussionThreadCreatedEvent} then {@link CommentPostedEvent}. Those
 * are paired into one {@code hub.publish} so a long-poll waiter at head receives both (BS-20). Tag
 * catalogue replace (including strip) arrives as {@link TagDomainEventsCommitted} and is likewise
 * one {@code hub.publish} (BS-24).
 */
@Component
public final class EventTranslator {

    private static final Logger log = LoggerFactory.getLogger(EventTranslator.class);

    private static final List<EntityType<?>> NAMED_TYPES = List.of(
            EntityType.CLASS,
            EntityType.OBJECT_PROPERTY,
            EntityType.DATA_PROPERTY,
            EntityType.ANNOTATION_PROPERTY,
            EntityType.NAMED_INDIVIDUAL);

    private final ProjectRuntimeRegistry registry;

    private final ProjectEventHub hub;

    private final SubscriptionRevoker revoker;

    /** Thread ids waiting for the matching first {@link CommentPostedEvent} after create. */
    private final ConcurrentHashMap<UUID, DiscussionThreadCreatedEvent> pendingThreadCreated =
            new ConcurrentHashMap<>();

    public EventTranslator(ProjectRuntimeRegistry registry, ProjectEventHub hub, SubscriptionRevoker revoker) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.hub = Objects.requireNonNull(hub, "hub");
        this.revoker = Objects.requireNonNull(revoker, "revoker");
    }

    @EventListener
    public void onRevision(RevisionCommittedEvent event) {
        try {
            translate(event);
        } catch (RuntimeException ex) {
            log.error(
                    "failed to translate revision {} of {}",
                    event.revision().number().value(),
                    event.projectId(),
                    ex);
            try {
                hub.resync(event.projectId());
            } catch (RuntimeException nested) {
                log.error("failed to ask clients to resync {}", event.projectId(), nested);
            }
        }
    }

    @EventListener
    public void onRoleAssignments(RoleAssignmentsChanged event) {
        ProjectId projectId = event.projectId();
        try {
            Optional<ProjectHandle> held = registry.peek(projectId);
            if (held.isPresent()) {
                publishPermissions(held.get(), projectId);
            } else if (!hub.subscribers(projectId).isEmpty()) {
                // SSE can outlive idle eviction; get may reacquire or find the project owned elsewhere.
                try {
                    publishPermissions(registry.get(projectId), projectId);
                } catch (ProjectOwnedElsewhereException ex) {
                    log.warn("skipping permissions push for {}: held elsewhere", projectId, ex);
                } catch (RuntimeException ex) {
                    log.error("failed to translate role assignments for {}", projectId, ex);
                }
            }
        } catch (RuntimeException ex) {
            log.error("failed to translate role assignments for {}", projectId, ex);
        }
        // Outside every lock so AccessService can query, after PermissionsChanged is queued.
        // If ACL checks fail, disconnect everyone for this project (fail closed); clients with
        // VIEW_PROJECT can reconnect. Revoke does not load a runtime.
        try {
            revoker.revoke(projectId);
        } catch (RuntimeException ex) {
            log.error("failed to revoke event subscriptions for {}", projectId, ex);
            try {
                hub.disconnectAll(projectId);
            } catch (RuntimeException nested) {
                log.error("failed to force-disconnect subscribers for {}", projectId, nested);
            }
        }
    }

    private void publishPermissions(ProjectHandle handle, ProjectId projectId) {
        try {
            // Generation lock then the hub lock, same order as a revision listener.
            handle.gate().generate(() -> {
                long revNo = handle.runtime().head().value();
                hub.publish(projectId, List.of(new PermissionsChanged(revNo, projectId.toString())));
                return null;
            });
        } catch (RuntimeException ex) {
            log.error("failed to translate role assignments for {}", projectId, ex);
        }
    }

    @EventListener
    public void onDiscussionThreadCreated(DiscussionThreadCreatedEvent event) {
        // Hold until CommentPostedEvent for the first comment so both share one hub.publish.
        pendingThreadCreated.put(event.threadId(), event);
    }

    @EventListener
    public void onCommentPosted(CommentPostedEvent event) {
        DiscussionThreadCreatedEvent created = pendingThreadCreated.remove(event.threadId());
        EventEntity entity = new EventEntity(event.entityIri(), event.entityType());
        EventDiscussionComment comment = EventDiscussionComment.from(event.comment());
        if (created != null) {
            publishSharedHead(
                    event.projectId(),
                    revNo -> List.of(
                            new DiscussionThreadCreated(
                                    revNo,
                                    created.threadId(),
                                    new EventEntity(created.entityIri(), created.entityType()),
                                    EventDiscussionComment.from(created.firstComment())),
                            new CommentPosted(
                                    revNo,
                                    event.threadId(),
                                    entity,
                                    comment,
                                    event.entityCommentCount(),
                                    event.openThreadCommentCount())));
            return;
        }
        publishSharedHead(
                event.projectId(),
                revNo -> List.of(new CommentPosted(
                        revNo,
                        event.threadId(),
                        entity,
                        comment,
                        event.entityCommentCount(),
                        event.openThreadCommentCount())));
    }

    @EventListener
    public void onCommentUpdated(CommentUpdatedEvent event) {
        publishSharedHead(
                event.projectId(),
                revNo -> List.of(
                        new CommentUpdated(revNo, event.threadId(), EventDiscussionComment.from(event.comment()))));
    }

    @EventListener
    public void onCommentDeleted(CommentDeletedEvent event) {
        publishSharedHead(
                event.projectId(),
                revNo -> List.of(new CommentDeleted(
                        revNo,
                        event.threadId(),
                        event.commentId(),
                        new EventEntity(event.entityIri(), event.entityType()))));
    }

    @EventListener
    public void onDiscussionThreadStatusChanged(DiscussionThreadStatusChangedEvent event) {
        publishSharedHead(
                event.projectId(),
                revNo -> List.of(new DiscussionThreadStatusChanged(
                        revNo,
                        event.threadId(),
                        new EventEntity(event.entityIri(), event.entityType()),
                        event.status().name(),
                        event.openCommentCount())));
    }

    @EventListener
    public void onTagDomainEventsCommitted(TagDomainEventsCommitted committed) {
        // Catalogue replace (+ optional strip) in one publish so long-poll at head gets all (P6-96).
        publishSharedHead(committed.projectId(), revNo -> {
            List<ProjectEvent> out = new ArrayList<>();
            for (Object raw : committed.events()) {
                switch (raw) {
                    case ProjectTagsChangedEvent event ->
                        out.add(new ProjectTagsChanged(revNo, tagSummaries(event.tags())));
                    case EntityTagsChangedEvent event ->
                        out.add(new EntityTagsChanged(
                                revNo,
                                new EventEntity(event.entityIri(), event.entityType()),
                                tagSummaries(event.tags())));
                    default ->
                        throw new IllegalStateException(
                                "unexpected tag domain event: " + raw.getClass().getName());
                }
            }
            return List.copyOf(out);
        });
    }

    @EventListener
    public void onEntityTagsChanged(EntityTagsChangedEvent event) {
        // Entity-only diff (UpdateEntityTags); catalogue replace uses TagDomainEventsCommitted.
        publishSharedHead(
                event.projectId(),
                revNo -> List.of(new EntityTagsChanged(
                        revNo, new EventEntity(event.entityIri(), event.entityType()), tagSummaries(event.tags()))));
    }

    private static List<EventTagSummary> tagSummaries(List<ProjectTag> tags) {
        return tags.stream().map(EventTagSummary::from).toList();
    }

    private void publishSharedHead(ProjectId projectId, LongFunction<List<ProjectEvent>> factory) {
        try {
            ProjectHandle handle = registry.get(projectId);
            handle.gate().generate(() -> {
                long revNo = handle.runtime().head().value();
                hub.publish(projectId, factory.apply(revNo));
                return null;
            });
        } catch (RuntimeException ex) {
            log.error("failed to publish shared-head event for {}", projectId, ex);
        }
    }

    private void translate(RevisionCommittedEvent event) {
        Revision revision = event.revision();
        long revNo = revision.number().value();
        List<ProjectEvent> events = new ArrayList<>();
        events.add(new ProjectChanged(
                revNo,
                revision.user().value(),
                revision.timestamp(),
                revision.description(),
                revision.changes().size()));
        if (!event.silent()) {
            // Do not call registry.get here: a cache miss retires this runtime and clears lastDelta.
            ProjectRuntime runtime = registry.peek(event.projectId())
                    .orElseThrow(() -> new IllegalStateException("project runtime is not loaded"))
                    .runtime();
            appendHierarchies(events, revNo, runtime);
            appendBrowserText(events, revNo, runtime);
            appendFrames(events, revNo, revision.changes(), runtime);
        }
        hub.publish(event.projectId(), List.copyOf(events));
    }

    private static void appendHierarchies(List<ProjectEvent> events, long revNo, ProjectRuntime runtime) {
        appendHierarchy(
                events,
                revNo,
                HierarchyKind.CLASS,
                runtime.view(ClassHierarchyView.class).lastDelta());
        appendHierarchy(
                events,
                revNo,
                HierarchyKind.OBJECT_PROPERTY,
                runtime.view(ObjectPropertyHierarchyView.class).lastDelta());
        appendHierarchy(
                events,
                revNo,
                HierarchyKind.DATA_PROPERTY,
                runtime.view(DataPropertyHierarchyView.class).lastDelta());
        appendHierarchy(
                events,
                revNo,
                HierarchyKind.ANNOTATION_PROPERTY,
                runtime.view(AnnotationPropertyHierarchyView.class).lastDelta());
    }

    private static <E extends OWLEntity> void appendHierarchy(
            List<ProjectEvent> events, long revNo, HierarchyKind kind, HierarchyDelta<E> delta) {
        if (delta.added().isEmpty() && delta.removed().isEmpty()) {
            return;
        }
        events.add(new EntityHierarchyChanged(revNo, kind.path(), links(delta.added()), links(delta.removed())));
    }

    private static <E extends OWLEntity> List<HierarchyLink> links(Set<HierarchyEdge<E>> edges) {
        return edges.stream()
                .map(edge -> new HierarchyLink(
                        edge.parent().getIRI().toString(), edge.child().getIRI().toString()))
                .sorted(Comparator.comparing(HierarchyLink::parent).thenComparing(HierarchyLink::child))
                .toList();
    }

    private static void appendBrowserText(List<ProjectEvent> events, long revNo, ProjectRuntime runtime) {
        DisplayNameView names = runtime.view(DisplayNameView.class);
        for (OWLEntity entity : sorted(names.lastChanged())) {
            events.add(new BrowserTextChanged(revNo, entityOf(entity), names.displayName(entity)));
        }
    }

    private static void appendFrames(
            List<ProjectEvent> events, long revNo, List<OntologyChange> changes, ProjectRuntime runtime) {
        for (OWLEntity entity : frameSubjects(changes, runtime.ontologies())) {
            events.add(new EntityFrameChanged(revNo, entityOf(entity)));
        }
    }

    private static List<OWLEntity> frameSubjects(List<OntologyChange> changes, ProjectOntologies ontologies) {
        Set<OWLEntity> subjects = new LinkedHashSet<>();
        OWLDataFactory data = ontologies.dataFactory();
        for (OntologyChange change : changes) {
            Optional<OWLAxiom> axiom = change.axiom();
            if (axiom.isEmpty()) {
                continue;
            }
            OWLObject subject = AxiomSubjectProviderEx.getSubject(axiom.get());
            if (subject instanceof OWLEntity entity) {
                subjects.add(entity);
            } else if (subject instanceof IRI iri) {
                addNamedAt(data, ontologies, changes, iri, subjects);
            }
        }
        return sorted(subjects);
    }

    private static void addNamedAt(
            OWLDataFactory data,
            ProjectOntologies ontologies,
            List<OntologyChange> changes,
            IRI iri,
            Set<OWLEntity> subjects) {
        for (EntityType<?> type : NAMED_TYPES) {
            OWLEntity entity = data.getOWLEntity(asEntityType(type), iri);
            if (ontologies.containsEntity(entity) || mentioned(changes, entity)) {
                subjects.add(entity);
            }
        }
    }

    private static boolean mentioned(List<OntologyChange> changes, OWLEntity entity) {
        for (OntologyChange change : changes) {
            if (change.signature().contains(entity)) {
                return true;
            }
        }
        return false;
    }

    private static List<OWLEntity> sorted(Collection<OWLEntity> entities) {
        return entities.stream()
                .sorted(Comparator.comparing(
                                (OWLEntity entity) -> entity.getIRI().toString())
                        .thenComparing(entity -> entity.getEntityType().getName()))
                .toList();
    }

    private static EventEntity entityOf(OWLEntity entity) {
        return new EventEntity(entity.getIRI().toString(), entityType(entity));
    }

    private static String entityType(OWLEntity entity) {
        return switch (entity) {
            case OWLClass ignored -> "CLASS";
            case OWLObjectProperty ignored -> "OBJECT_PROPERTY";
            case OWLDataProperty ignored -> "DATA_PROPERTY";
            case OWLAnnotationProperty ignored -> "ANNOTATION_PROPERTY";
            case OWLNamedIndividual ignored -> "NAMED_INDIVIDUAL";
            case OWLDatatype ignored -> "DATATYPE";
            default -> entity.getEntityType().getName();
        };
    }

    @SuppressWarnings("unchecked")
    private static EntityType<OWLEntity> asEntityType(EntityType<?> type) {
        return (EntityType<OWLEntity>) type;
    }
}
