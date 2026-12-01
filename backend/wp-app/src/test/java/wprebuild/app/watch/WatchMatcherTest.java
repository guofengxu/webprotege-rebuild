package wprebuild.app.watch;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLNamedIndividual;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.hierarchy.AnnotationPropertyHierarchyView;
import wprebuild.kernel.hierarchy.ClassHierarchyView;
import wprebuild.kernel.hierarchy.DataPropertyHierarchyView;
import wprebuild.kernel.hierarchy.ObjectPropertyHierarchyView;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.ontology.OwlApiProjectOntologies;

/** BS-21: ENTITY / BRANCH matching against asserted hierarchy (P6-88). */
class WatchMatcherTest {

    private static final OntologyKey ONTOLOGY = OntologyKey.of(1);

    private static final ProjectId PROJECT = ProjectId.of("11111111-1111-4111-8111-111111111111");

    private static final Instant NOW = Instant.parse("2026-01-15T12:00:00Z");

    private static final UserId ALICE = new UserId("alice");

    private static final UserId BOB = new UserId("bob");

    private OWLDataFactory data;

    private OWLClass classA;

    private OWLClass classB;

    private OWLClass classC;

    private OWLNamedIndividual instanceOfC;

    private WatchMatcher.Index index;

    @BeforeEach
    void buildHierarchy() {
        OwlApiProjectOntologies ontologies = OwlApiProjectOntologies.empty();
        data = ontologies.dataFactory();
        classA = data.getOWLClass(IRI.create("http://example.org/A"));
        classB = data.getOWLClass(IRI.create("http://example.org/B"));
        classC = data.getOWLClass(IRI.create("http://example.org/C"));
        instanceOfC = data.getOWLNamedIndividual(IRI.create("http://example.org/i"));
        ontologies.apply(List.of(
                new DeclareOntology(ONTOLOGY, Optional.empty(), Optional.empty()),
                new AddAxiom(ONTOLOGY, data.getOWLDeclarationAxiom(classA)),
                new AddAxiom(ONTOLOGY, data.getOWLDeclarationAxiom(classB)),
                new AddAxiom(ONTOLOGY, data.getOWLDeclarationAxiom(classC)),
                new AddAxiom(ONTOLOGY, data.getOWLDeclarationAxiom(instanceOfC)),
                new AddAxiom(ONTOLOGY, data.getOWLSubClassOfAxiom(classB, classA)),
                new AddAxiom(ONTOLOGY, data.getOWLSubClassOfAxiom(classC, classB)),
                new AddAxiom(ONTOLOGY, data.getOWLClassAssertionAxiom(classC, instanceOfC))));
        ClassHierarchyView classes = new ClassHierarchyView();
        ObjectPropertyHierarchyView objectProperties = new ObjectPropertyHierarchyView();
        DataPropertyHierarchyView dataProperties = new DataPropertyHierarchyView();
        AnnotationPropertyHierarchyView annotationProperties = new AnnotationPropertyHierarchyView();
        classes.rebuild(ontologies);
        objectProperties.rebuild(ontologies);
        dataProperties.rebuild(ontologies);
        annotationProperties.rebuild(ontologies);
        index = new WatchMatcher.Index(ontologies, classes, objectProperties, dataProperties, annotationProperties);
    }

    @Test
    void branch_watch_hits_descendant() {
        List<EntityWatch> watches = List.of(watch(ALICE, classA, WatchType.BRANCH));

        Map<UserId, List<OWLEntity>> hits = WatchMatcher.match(List.of(classC), watches, index, false);

        assertThat(hits.get(ALICE)).containsExactly(classC);
    }

    @Test
    void entity_watch_does_not_hit_via_ancestor() {
        List<EntityWatch> watches = List.of(watch(ALICE, classA, WatchType.ENTITY));

        Map<UserId, List<OWLEntity>> hits = WatchMatcher.match(List.of(classC), watches, index, false);

        assertThat(hits).isEmpty();
    }

    @Test
    void branch_watch_on_class_hits_its_direct_instance() {
        List<EntityWatch> watches = List.of(watch(ALICE, classC, WatchType.BRANCH));

        Map<UserId, List<OWLEntity>> hits = WatchMatcher.match(List.of(instanceOfC), watches, index, false);

        assertThat(hits.get(ALICE)).containsExactly(instanceOfC);
    }

    @Test
    void deleted_entity_hits_its_entity_watch() {
        OWLClass gone = data.getOWLClass(IRI.create("http://example.org/Gone"));
        List<EntityWatch> watches = List.of(watch(BOB, gone, WatchType.ENTITY));

        Map<UserId, List<OWLEntity>> hits = WatchMatcher.match(List.of(gone), watches, index, false);

        assertThat(hits.get(BOB)).containsExactly(gone);
    }

    @Test
    void over_subject_threshold_uses_direct_match_only() {
        List<EntityWatch> watches =
                List.of(watch(ALICE, classA, WatchType.BRANCH), watch(BOB, classC, WatchType.BRANCH));

        Map<UserId, List<OWLEntity>> hits = WatchMatcher.match(List.of(classC), watches, index, true);

        assertThat(hits).doesNotContainKey(ALICE);
        assertThat(hits.get(BOB)).containsExactly(classC);
    }

    private static EntityWatch watch(UserId userId, OWLEntity entity, WatchType watchType) {
        return new EntityWatch(
                PROJECT,
                userId,
                entity.getIRI().toString(),
                entity.getEntityType().getName(),
                watchType,
                NOW,
                NOW);
    }
}
