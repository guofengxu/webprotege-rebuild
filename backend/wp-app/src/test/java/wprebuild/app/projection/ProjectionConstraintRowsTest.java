package wprebuild.app.projection;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLDataProperty;
import org.semanticweb.owlapi.model.OWLDatatype;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLNamedIndividual;
import org.semanticweb.owlapi.model.OWLObjectProperty;
import wprebuild.app.projection.ProjectionSnapshot.EnumerationMemberRow;
import wprebuild.app.projection.ProjectionSnapshot.FunctionalPropertyRow;
import wprebuild.app.projection.ProjectionSnapshot.RestrictionRow;
import wprebuild.kernel.change.AddAxiom;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.change.RemoveAxiom;
import wprebuild.kernel.codec.OfnZipSnapshotCodec;
import wprebuild.kernel.hierarchy.AnnotationPropertyHierarchyView;
import wprebuild.kernel.hierarchy.ClassHierarchyView;
import wprebuild.kernel.hierarchy.DataPropertyHierarchyView;
import wprebuild.kernel.hierarchy.ObjectPropertyHierarchyView;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.ontology.MutableProjectOntologies;
import wprebuild.kernel.ontology.OwlApiProjectOntologies;
import wprebuild.kernel.ontology.ProjectOntologies;
import wprebuild.kernel.revision.InMemoryRevisionLog;
import wprebuild.kernel.revision.InMemorySnapshotStore;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.runtime.ProjectRuntimeLoader;

/** Extracts restriction, functional-property, and enumeration rows (P9-01, ADR-016 §2). */
class ProjectionConstraintRowsTest {

    private static final OntologyKey ONTOLOGY = OntologyKey.of(1);

    private static final String NS = "http://example.org/p9#";

    private static final String OBJECT_PROPERTY = "OBJECT_PROPERTY";

    private static final String DATA_PROPERTY = "DATA_PROPERTY";

    private final OWLDataFactory data = OWLManager.getOWLDataFactory();

    private final OWLClass pallet = cls("Pallet");

    private final OWLClass location = cls("Location");

    private final OWLClass skipClass = cls("SkipClass");

    private final OWLClass primaryColour = cls("PrimaryColour");

    private final OWLObjectProperty storedAt = obj("storedAt");

    private final OWLObjectProperty hasPart = obj("hasPart");

    private final OWLDataProperty weight = dataProp("weight");

    private final OWLDataProperty colour = dataProp("colour");

    private final OWLDatatype colourCode = data.getOWLDatatype(IRI.create(NS + "ColourCode"));

    private final OWLNamedIndividual loc1 = ind("loc1");

    private final OWLNamedIndividual loc2 = ind("loc2");

    private final OWLNamedIndividual pal1 = ind("pal1");

    private final OWLNamedIndividual pal2 = ind("pal2");

    private final OWLNamedIndividual red = ind("red");

    private final OWLNamedIndividual green = ind("green");

    @Test
    void extracts_each_supported_cardinality_restriction() {
        Collected collected = collectAll(ontologies(restrictionAxioms()));

        OWLDatatype decimal = data.getOWLDatatype(IRI.create("http://www.w3.org/2001/XMLSchema#decimal"));
        assertThat(collected.restrictions())
                .containsExactly(
                        new RestrictionRow(iri(pallet), iri(colour), DATA_PROPERTY, null, 0, null),
                        dataMin(pallet, colour, 1, data.getRDFPlainLiteral()),
                        dataExact(pallet, colour, 1, data.getRDFPlainLiteral()),
                        objectMin(pallet, hasPart, 2, null),
                        new RestrictionRow(iri(pallet), iri(storedAt), OBJECT_PROPERTY, null, 0, null),
                        objectMax(pallet, storedAt, 5, location),
                        objectMin(pallet, storedAt, 1, location),
                        objectExact(pallet, storedAt, 1, location),
                        dataMax(pallet, weight, 3, null),
                        dataMin(pallet, weight, 1, decimal));
        assertThat(collected.restrictions()).noneMatch(row -> Integer.valueOf(0).equals(row.minCount()));
    }

    @Test
    void filler_thing_literal_named_or_anonymous() {
        OWLAxiom thingFiller =
                data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectSomeValuesFrom(storedAt, data.getOWLThing()));
        OWLAxiom literalFiller =
                data.getOWLSubClassOfAxiom(pallet, data.getOWLDataSomeValuesFrom(weight, data.getTopDatatype()));
        OWLAxiom namedClass = data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectSomeValuesFrom(storedAt, location));
        OWLAxiom namedDatatype =
                data.getOWLSubClassOfAxiom(pallet, data.getOWLDataSomeValuesFrom(colour, data.getRDFPlainLiteral()));
        OWLAxiom anonymousObject = data.getOWLSubClassOfAxiom(
                skipClass,
                data.getOWLObjectSomeValuesFrom(storedAt, data.getOWLObjectIntersectionOf(location, pallet)));
        OWLAxiom anonymousData = data.getOWLSubClassOfAxiom(
                skipClass, data.getOWLDataSomeValuesFrom(colour, data.getOWLDataOneOf(data.getOWLLiteral("x"))));

        Collected collected = collectAll(
                ontologies(thingFiller, literalFiller, namedClass, namedDatatype, anonymousObject, anonymousData));

        assertThat(collected.restrictions())
                .containsExactly(
                        dataMin(pallet, colour, 1, data.getRDFPlainLiteral()),
                        objectMin(pallet, storedAt, 1, null),
                        objectMin(pallet, storedAt, 1, location),
                        dataMin(pallet, weight, 1, null));
    }

    @Test
    void skips_unsupported_restriction_shapes() {
        OWLAxiom onThing =
                data.getOWLSubClassOfAxiom(data.getOWLThing(), data.getOWLObjectSomeValuesFrom(storedAt, location));
        OWLAxiom inverse = data.getOWLSubClassOfAxiom(
                skipClass, data.getOWLObjectSomeValuesFrom(data.getOWLObjectInverseOf(storedAt), location));
        OWLAxiom intersection = data.getOWLSubClassOfAxiom(
                skipClass,
                data.getOWLObjectIntersectionOf(location, data.getOWLObjectSomeValuesFrom(storedAt, location)));
        OWLAxiom equivalentRestriction =
                data.getOWLEquivalentClassesAxiom(skipClass, data.getOWLObjectSomeValuesFrom(storedAt, location));
        OWLAxiom minZero = data.getOWLSubClassOfAxiom(skipClass, data.getOWLObjectMinCardinality(0, storedAt));
        OWLAxiom dataMinZero = data.getOWLSubClassOfAxiom(skipClass, data.getOWLDataMinCardinality(0, weight));

        Collected collected =
                collectAll(ontologies(onThing, inverse, intersection, equivalentRestriction, minZero, dataMinZero));

        assertThat(collected.restrictions()).isEmpty();
        assertThat(collected.enumerations()).isEmpty();
    }

    @Test
    void extracts_functional_object_and_data_properties() {
        Collected collected = collectAll(ontologies(
                data.getOWLFunctionalObjectPropertyAxiom(storedAt),
                data.getOWLFunctionalDataPropertyAxiom(weight),
                data.getOWLFunctionalObjectPropertyAxiom(data.getOWLObjectInverseOf(hasPart))));

        assertThat(collected.functional())
                .containsExactly(
                        new FunctionalPropertyRow(iri(storedAt), OBJECT_PROPERTY),
                        new FunctionalPropertyRow(iri(weight), DATA_PROPERTY));
    }

    @Test
    void extracts_four_enumeration_forms() {
        Collected collected = collectAll(ontologies(enumerationAxioms()));

        String xsdString = data.getOWLLiteral("blue").getDatatype().getIRI().toString();
        String langString =
                data.getOWLLiteral("red", "en").getDatatype().getIRI().toString();
        assertThat(collected.enumerations())
                .containsExactly(
                        new EnumerationMemberRow(iri(colourCode), "DATATYPE", 1, "LITERAL", "G", xsdString),
                        new EnumerationMemberRow(iri(colourCode), "DATATYPE", 1, "LITERAL", "R", xsdString),
                        new EnumerationMemberRow(iri(pallet), "CLASS", 1, "INDIVIDUAL", iri(pal1), null),
                        new EnumerationMemberRow(iri(pallet), "CLASS", 1, "INDIVIDUAL", iri(pal2), null),
                        new EnumerationMemberRow(iri(primaryColour), "CLASS", 1, "INDIVIDUAL", iri(green), null),
                        new EnumerationMemberRow(iri(primaryColour), "CLASS", 1, "INDIVIDUAL", iri(red), null),
                        new EnumerationMemberRow(iri(colour), DATA_PROPERTY, 1, "LITERAL", "blue", xsdString),
                        new EnumerationMemberRow(iri(colour), DATA_PROPERTY, 1, "LITERAL", "red", langString));
        assertThat(collected.enumerations()).allSatisfy(row -> {
            if ("LITERAL".equals(row.memberKind())) {
                assertThat(row.datatypeIri()).isNotNull();
            } else {
                assertThat(row.datatypeIri()).isNull();
            }
        });
    }

    @Test
    void enumeration_numbers_do_not_depend_on_axiom_order() {
        OWLAxiom first = data.getOWLDataPropertyRangeAxiom(colour, data.getOWLDataOneOf(data.getOWLLiteral("b")));
        OWLAxiom second = data.getOWLDataPropertyRangeAxiom(colour, data.getOWLDataOneOf(data.getOWLLiteral("a")));

        Collected forward = collectAll(ontologies(first, second));
        Collected reverse = collectAll(ontologies(second, first));

        assertThat(forward.enumerations()).isEqualTo(reverse.enumerations());
        assertThat(forward.enumerations())
                .extracting(EnumerationMemberRow::enumerationNo)
                .containsExactly(1, 2);
        assertThat(forward.enumerations())
                .extracting(EnumerationMemberRow::member)
                .containsExactly("a", "b");
    }

    @Test
    void skips_object_one_of_that_contains_an_anonymous_individual() {
        OWLAxiom mixed =
                data.getOWLSubClassOfAxiom(skipClass, data.getOWLObjectOneOf(pal1, data.getOWLAnonymousIndividual()));
        OWLAxiom equivalentMixed = data.getOWLEquivalentClassesAxiom(
                skipClass, data.getOWLObjectOneOf(pal1, data.getOWLAnonymousIndividual()));

        Collected collected = collectAll(ontologies(mixed, equivalentMixed));

        assertThat(collected.enumerations()).isEmpty();
    }

    @Test
    void language_tagged_literals_keep_lexical_form_and_drop_the_tag() {
        OWLAxiom axiom = data.getOWLDataPropertyRangeAxiom(
                colour, data.getOWLDataOneOf(data.getOWLLiteral("red", "en"), data.getOWLLiteral("red", "zh")));

        Collected collected = collectAll(ontologies(axiom));

        String langString =
                data.getOWLLiteral("red", "en").getDatatype().getIRI().toString();
        assertThat(collected.enumerations())
                .containsExactly(new EnumerationMemberRow(iri(colour), DATA_PROPERTY, 1, "LITERAL", "red", langString));
    }

    @Test
    void compute_matches_compute_for_all_signature_iris() {
        ProjectRuntime runtime = runtime(allFormsAxioms());
        Set<IRI> all = runtime.ontologies().signature().toList().stream()
                .map(OWLEntity::getIRI)
                .collect(Collectors.toUnmodifiableSet());

        ProjectionSnapshot full = ProjectionRows.compute(runtime);
        ProjectionSnapshot bySubjects = ProjectionRows.computeFor(runtime, all);

        assertThat(bySubjects).isEqualTo(full);
        assertThat(full.restrictions()).isNotEmpty();
        assertThat(full.functional()).isNotEmpty();
        assertThat(full.enumerations()).isNotEmpty();
    }

    @Test
    void compute_for_one_class_keeps_only_that_class_constraints() {
        ProjectRuntime runtime = runtime(allFormsAxioms());

        ProjectionSnapshot snapshot = ProjectionRows.computeFor(runtime, Set.of(pallet.getIRI()));

        assertThat(snapshot.restrictions()).isNotEmpty();
        assertThat(snapshot.restrictions()).allMatch(row -> row.classIri().equals(iri(pallet)));
        assertThat(snapshot.enumerations()).isNotEmpty();
        assertThat(snapshot.enumerations()).allMatch(row -> row.ownerIri().equals(iri(pallet)));
        assertThat(snapshot.functional()).isEmpty();
    }

    @Test
    void removing_datatype_definition_includes_defined_datatype_in_affected_subjects() {
        OWLAxiom axiom = data.getOWLDatatypeDefinitionAxiom(colourCode, data.getOWLDataOneOf(data.getOWLLiteral("R")));

        Set<IRI> subjects = AffectedSubjects.of(List.of(new RemoveAxiom(ONTOLOGY, axiom)));

        assertThat(subjects).contains(colourCode.getIRI());
    }

    private List<OWLAxiom> restrictionAxioms() {
        OWLDatatype decimal = data.getOWLDatatype(IRI.create("http://www.w3.org/2001/XMLSchema#decimal"));
        return List.of(
                data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectSomeValuesFrom(storedAt, location)),
                data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectMinCardinality(2, hasPart)),
                data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectMaxCardinality(5, storedAt, location)),
                data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectExactCardinality(1, storedAt, location)),
                data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectExactCardinality(0, storedAt)),
                data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectMinCardinality(0, storedAt, location)),
                data.getOWLSubClassOfAxiom(pallet, data.getOWLDataSomeValuesFrom(colour, data.getRDFPlainLiteral())),
                data.getOWLSubClassOfAxiom(pallet, data.getOWLDataMinCardinality(1, weight, decimal)),
                data.getOWLSubClassOfAxiom(pallet, data.getOWLDataMaxCardinality(3, weight)),
                data.getOWLSubClassOfAxiom(
                        pallet, data.getOWLDataExactCardinality(1, colour, data.getRDFPlainLiteral())),
                data.getOWLSubClassOfAxiom(pallet, data.getOWLDataExactCardinality(0, colour)),
                data.getOWLSubClassOfAxiom(pallet, data.getOWLDataMinCardinality(0, weight)));
    }

    private List<OWLAxiom> enumerationAxioms() {
        return List.of(
                data.getOWLDataPropertyRangeAxiom(
                        colour, data.getOWLDataOneOf(data.getOWLLiteral("red", "en"), data.getOWLLiteral("blue"))),
                data.getOWLDatatypeDefinitionAxiom(
                        colourCode, data.getOWLDataOneOf(data.getOWLLiteral("R"), data.getOWLLiteral("G"))),
                data.getOWLEquivalentClassesAxiom(primaryColour, data.getOWLObjectOneOf(red, green)),
                data.getOWLSubClassOfAxiom(pallet, data.getOWLObjectOneOf(pal1, pal2)));
    }

    private List<OWLAxiom> allFormsAxioms() {
        List<OWLAxiom> axioms = new ArrayList<>();
        axioms.addAll(restrictionAxioms());
        axioms.addAll(enumerationAxioms());
        axioms.add(data.getOWLFunctionalObjectPropertyAxiom(storedAt));
        axioms.add(data.getOWLFunctionalDataPropertyAxiom(weight));
        axioms.add(data.getOWLSubClassOfAxiom(location, data.getOWLObjectSomeValuesFrom(hasPart, data.getOWLThing())));
        axioms.add(data.getOWLSubClassOfAxiom(
                skipClass,
                data.getOWLObjectIntersectionOf(location, data.getOWLObjectSomeValuesFrom(storedAt, location))));
        axioms.add(data.getOWLEquivalentClassesAxiom(skipClass, data.getOWLObjectSomeValuesFrom(storedAt, location)));
        axioms.add(data.getOWLSubClassOfAxiom(
                skipClass, data.getOWLObjectSomeValuesFrom(data.getOWLObjectInverseOf(storedAt), location)));
        axioms.add(data.getOWLSubClassOfAxiom(data.getOWLThing(), data.getOWLObjectSomeValuesFrom(storedAt, location)));
        axioms.add(
                data.getOWLSubClassOfAxiom(skipClass, data.getOWLObjectOneOf(pal1, data.getOWLAnonymousIndividual())));
        axioms.add(data.getOWLDeclarationAxiom(loc1));
        axioms.add(data.getOWLDeclarationAxiom(loc2));
        return List.copyOf(axioms);
    }

    private Collected collectAll(ProjectOntologies ontologies) {
        return collect(ontologies, signatureIris(ontologies));
    }

    private static Collected collect(ProjectOntologies ontologies, Set<IRI> subjects) {
        List<RestrictionRow> restrictions = new ArrayList<>();
        List<FunctionalPropertyRow> functional = new ArrayList<>();
        List<EnumerationMemberRow> enumerations = new ArrayList<>();
        ProjectionConstraintRows.collect(ontologies, subjects, restrictions, functional, enumerations);
        return new Collected(restrictions, functional, enumerations);
    }

    private ProjectOntologies ontologies(OWLAxiom... axioms) {
        return ontologies(List.of(axioms));
    }

    private ProjectOntologies ontologies(List<OWLAxiom> axioms) {
        MutableProjectOntologies project = OwlApiProjectOntologies.empty();
        List<OntologyChange> changes = new ArrayList<>();
        changes.add(new DeclareOntology(ONTOLOGY, Optional.of(IRI.create(NS + "ont")), Optional.empty()));
        for (OWLAxiom axiom : axioms) {
            changes.add(new AddAxiom(ONTOLOGY, axiom));
        }
        project.apply(changes);
        return project;
    }

    private ProjectRuntime runtime(List<OWLAxiom> axioms) {
        MutableProjectOntologies project = OwlApiProjectOntologies.empty();
        List<OntologyChange> changes = new ArrayList<>();
        changes.add(new DeclareOntology(ONTOLOGY, Optional.of(IRI.create(NS + "ont")), Optional.empty()));
        for (OWLAxiom axiom : axioms) {
            changes.add(new AddAxiom(ONTOLOGY, axiom));
        }
        project.apply(changes);
        OfnZipSnapshotCodec codec = new OfnZipSnapshotCodec();
        ProjectId projectId = ProjectId.random();
        InMemorySnapshotStore store = new InMemorySnapshotStore();
        store.save(projectId, RevisionNumber.ZERO, codec.id(), codec.encode(project));
        return new ProjectRuntimeLoader(
                        new InMemoryRevisionLog(),
                        store,
                        codec,
                        List.of(
                                ClassHierarchyView::new,
                                ObjectPropertyHierarchyView::new,
                                DataPropertyHierarchyView::new,
                                AnnotationPropertyHierarchyView::new))
                .load(projectId);
    }

    private static Set<IRI> signatureIris(ProjectOntologies ontologies) {
        return ontologies.signature().toList().stream().map(OWLEntity::getIRI).collect(Collectors.toUnmodifiableSet());
    }

    private RestrictionRow objectMin(OWLClass cls, OWLObjectProperty property, int min, OWLClass filler) {
        return new RestrictionRow(iri(cls), iri(property), OBJECT_PROPERTY, min, null, fillerIri(filler));
    }

    private RestrictionRow objectMax(OWLClass cls, OWLObjectProperty property, int max, OWLClass filler) {
        return new RestrictionRow(iri(cls), iri(property), OBJECT_PROPERTY, null, max, fillerIri(filler));
    }

    private RestrictionRow objectExact(OWLClass cls, OWLObjectProperty property, int n, OWLClass filler) {
        return new RestrictionRow(iri(cls), iri(property), OBJECT_PROPERTY, n, n, fillerIri(filler));
    }

    private RestrictionRow dataMin(OWLClass cls, OWLDataProperty property, int min, OWLDatatype filler) {
        return new RestrictionRow(iri(cls), iri(property), DATA_PROPERTY, min, null, fillerIri(filler));
    }

    private RestrictionRow dataMax(OWLClass cls, OWLDataProperty property, int max, OWLDatatype filler) {
        return new RestrictionRow(iri(cls), iri(property), DATA_PROPERTY, null, max, fillerIri(filler));
    }

    private RestrictionRow dataExact(OWLClass cls, OWLDataProperty property, int n, OWLDatatype filler) {
        return new RestrictionRow(iri(cls), iri(property), DATA_PROPERTY, n, n, fillerIri(filler));
    }

    private static String fillerIri(OWLClass filler) {
        return filler == null ? null : filler.getIRI().toString();
    }

    private static String fillerIri(OWLDatatype filler) {
        return filler == null ? null : filler.getIRI().toString();
    }

    private OWLClass cls(String local) {
        return data.getOWLClass(IRI.create(NS + local));
    }

    private OWLObjectProperty obj(String local) {
        return data.getOWLObjectProperty(IRI.create(NS + local));
    }

    private OWLDataProperty dataProp(String local) {
        return data.getOWLDataProperty(IRI.create(NS + local));
    }

    private OWLNamedIndividual ind(String local) {
        return data.getOWLNamedIndividual(IRI.create(NS + local));
    }

    private static String iri(OWLEntity entity) {
        return entity.getIRI().toString();
    }

    private record Collected(
            List<RestrictionRow> restrictions,
            List<FunctionalPropertyRow> functional,
            List<EnumerationMemberRow> enumerations) {}
}
