package wprebuild.app.watch;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLObject;
import org.semanticweb.owlapi.util.AxiomSubjectProviderEx;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.ontology.ProjectOntologies;

/**
 * Affected entities of a revision for watch matching (BS-22). Same axiom-subject rule as
 * {@code events/EventTranslator.frameSubjects}; this module does not depend on {@code events}.
 */
public final class WatchSubjects {

    private static final List<EntityType<?>> NAMED_TYPES = List.of(
            EntityType.CLASS,
            EntityType.OBJECT_PROPERTY,
            EntityType.DATA_PROPERTY,
            EntityType.ANNOTATION_PROPERTY,
            EntityType.NAMED_INDIVIDUAL);

    private WatchSubjects() {}

    public static List<OWLEntity> of(List<OntologyChange> changes, ProjectOntologies ontologies) {
        Objects.requireNonNull(changes, "changes");
        Objects.requireNonNull(ontologies, "ontologies");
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

    @SuppressWarnings("unchecked")
    private static EntityType<OWLEntity> asEntityType(EntityType<?> type) {
        return (EntityType<OWLEntity>) type;
    }
}
