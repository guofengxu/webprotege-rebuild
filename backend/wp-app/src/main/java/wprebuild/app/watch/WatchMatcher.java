package wprebuild.app.watch;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLClassAssertionAxiom;
import org.semanticweb.owlapi.model.OWLClassExpression;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLNamedIndividual;
import org.springframework.stereotype.Component;
import wprebuild.kernel.hierarchy.AnnotationPropertyHierarchyView;
import wprebuild.kernel.hierarchy.ClassHierarchyView;
import wprebuild.kernel.hierarchy.DataPropertyHierarchyView;
import wprebuild.kernel.hierarchy.HierarchyView;
import wprebuild.kernel.hierarchy.ObjectPropertyHierarchyView;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.ontology.ProjectOntologies;
import wprebuild.kernel.runtime.ProjectRuntime;

/**
 * Matches a revision's affected entities against project watches (BS-21).
 *
 * <p>ENTITY hits only the watched entity. BRANCH hits the entity and related ancestors; a named
 * individual's related set includes its named types and those types' ancestors.
 */
@Component
public final class WatchMatcher {

    public Map<UserId, List<OWLEntity>> match(
            List<OWLEntity> subjects, List<EntityWatch> watches, ProjectRuntime runtime, boolean directOnly) {
        Objects.requireNonNull(runtime, "runtime");
        return match(subjects, watches, Index.of(runtime), directOnly);
    }

    static Map<UserId, List<OWLEntity>> match(
            List<OWLEntity> subjects, List<EntityWatch> watches, Index index, boolean directOnly) {
        Objects.requireNonNull(subjects, "subjects");
        Objects.requireNonNull(watches, "watches");
        Objects.requireNonNull(index, "index");
        if (subjects.isEmpty() || watches.isEmpty()) {
            return Map.of();
        }
        Map<EntityKey, List<EntityWatch>> byEntity = indexWatches(watches);
        Set<EntityKey> watchedKeys = byEntity.keySet();
        Map<OWLEntity, Set<OWLEntity>> relatedCache = new HashMap<>();
        Map<UserId, LinkedHashSet<OWLEntity>> aggregated = new LinkedHashMap<>();
        for (OWLEntity subject : subjects) {
            Objects.requireNonNull(subject, "subject");
            addDirectHits(subject, byEntity, aggregated);
            if (directOnly) {
                continue;
            }
            for (OWLEntity related : relatedWatched(subject, index, watchedKeys, relatedCache)) {
                addBranchHits(subject, related, byEntity, aggregated);
            }
        }
        return copy(aggregated);
    }

    private static void addDirectHits(
            OWLEntity subject,
            Map<EntityKey, List<EntityWatch>> byEntity,
            Map<UserId, LinkedHashSet<OWLEntity>> aggregated) {
        List<EntityWatch> direct = byEntity.get(EntityKey.of(subject));
        if (direct == null) {
            return;
        }
        for (EntityWatch watch : direct) {
            aggregated
                    .computeIfAbsent(watch.userId(), ignored -> new LinkedHashSet<>())
                    .add(subject);
        }
    }

    private static void addBranchHits(
            OWLEntity subject,
            OWLEntity related,
            Map<EntityKey, List<EntityWatch>> byEntity,
            Map<UserId, LinkedHashSet<OWLEntity>> aggregated) {
        List<EntityWatch> onRelated = byEntity.get(EntityKey.of(related));
        if (onRelated == null) {
            return;
        }
        for (EntityWatch watch : onRelated) {
            if (watch.watchType() == WatchType.BRANCH) {
                aggregated
                        .computeIfAbsent(watch.userId(), ignored -> new LinkedHashSet<>())
                        .add(subject);
            }
        }
    }

    private static Set<OWLEntity> relatedWatched(
            OWLEntity subject, Index index, Set<EntityKey> watchedKeys, Map<OWLEntity, Set<OWLEntity>> cache) {
        Set<OWLEntity> related = cache.computeIfAbsent(subject, key -> relatedAncestors(key, index));
        Set<OWLEntity> watched = new LinkedHashSet<>();
        for (OWLEntity entity : related) {
            if (watchedKeys.contains(EntityKey.of(entity))) {
                watched.add(entity);
            }
        }
        return watched;
    }

    private static Set<OWLEntity> relatedAncestors(OWLEntity subject, Index index) {
        if (subject.isOWLNamedIndividual()) {
            return individualRelated(subject.asOWLNamedIndividual(), index);
        }
        if (subject.isOWLClass()) {
            return ancestors(subject.asOWLClass(), index.classes);
        }
        if (subject.isOWLObjectProperty()) {
            return ancestors(subject.asOWLObjectProperty(), index.objectProperties);
        }
        if (subject.isOWLDataProperty()) {
            return ancestors(subject.asOWLDataProperty(), index.dataProperties);
        }
        if (subject.isOWLAnnotationProperty()) {
            return ancestors(subject.asOWLAnnotationProperty(), index.annotationProperties);
        }
        return Set.of();
    }

    private static Set<OWLEntity> individualRelated(OWLNamedIndividual individual, Index index) {
        Set<OWLEntity> related = new LinkedHashSet<>();
        for (OWLClass type : namedTypes(individual, index.ontologies)) {
            related.add(type);
            related.addAll(ancestors(type, index.classes));
        }
        return related;
    }

    private static Set<OWLClass> namedTypes(OWLNamedIndividual individual, ProjectOntologies ontologies) {
        Set<OWLClass> types = new LinkedHashSet<>();
        ontologies.referencingAxioms(individual).forEach(axiom -> {
            if (axiom instanceof OWLClassAssertionAxiom assertion) {
                addNamedType(individual, assertion, types);
            }
        });
        return types;
    }

    private static void addNamedType(OWLNamedIndividual individual, OWLClassAssertionAxiom axiom, Set<OWLClass> types) {
        if (!axiom.getIndividual().equals(individual)) {
            return;
        }
        OWLClassExpression type = axiom.getClassExpression();
        if (type instanceof OWLClass named) {
            types.add(named);
        }
    }

    private static <E extends OWLEntity> Set<OWLEntity> ancestors(E entity, HierarchyView<E> hierarchy) {
        Set<OWLEntity> ancestors = new LinkedHashSet<>();
        ArrayDeque<E> queue = new ArrayDeque<>(hierarchy.parents(entity));
        Set<E> seen = new LinkedHashSet<>();
        while (!queue.isEmpty()) {
            E parent = queue.removeFirst();
            if (!seen.add(parent)) {
                continue;
            }
            ancestors.add(parent);
            queue.addAll(hierarchy.parents(parent));
        }
        return ancestors;
    }

    private static Map<EntityKey, List<EntityWatch>> indexWatches(List<EntityWatch> watches) {
        Map<EntityKey, List<EntityWatch>> byEntity = new LinkedHashMap<>();
        for (EntityWatch watch : watches) {
            byEntity.computeIfAbsent(EntityKey.of(watch), ignored -> new ArrayList<>())
                    .add(watch);
        }
        return byEntity;
    }

    private static Map<UserId, List<OWLEntity>> copy(Map<UserId, LinkedHashSet<OWLEntity>> aggregated) {
        Map<UserId, List<OWLEntity>> result = new LinkedHashMap<>();
        aggregated.forEach((user, entities) -> result.put(user, List.copyOf(entities)));
        return Map.copyOf(result);
    }

    record Index(
            ProjectOntologies ontologies,
            ClassHierarchyView classes,
            ObjectPropertyHierarchyView objectProperties,
            DataPropertyHierarchyView dataProperties,
            AnnotationPropertyHierarchyView annotationProperties) {

        Index {
            Objects.requireNonNull(ontologies, "ontologies");
            Objects.requireNonNull(classes, "class hierarchy");
            Objects.requireNonNull(objectProperties, "object-property hierarchy");
            Objects.requireNonNull(dataProperties, "data-property hierarchy");
            Objects.requireNonNull(annotationProperties, "annotation-property hierarchy");
        }

        static Index of(ProjectRuntime runtime) {
            Objects.requireNonNull(runtime, "runtime");
            return new Index(
                    runtime.ontologies(),
                    runtime.view(ClassHierarchyView.class),
                    runtime.view(ObjectPropertyHierarchyView.class),
                    runtime.view(DataPropertyHierarchyView.class),
                    runtime.view(AnnotationPropertyHierarchyView.class));
        }
    }

    private record EntityKey(String iri, String type) {

        static EntityKey of(OWLEntity entity) {
            return new EntityKey(
                    entity.getIRI().toString(), entity.getEntityType().getName());
        }

        static EntityKey of(EntityWatch watch) {
            return new EntityKey(watch.entityIri(), watch.entityType());
        }
    }
}
