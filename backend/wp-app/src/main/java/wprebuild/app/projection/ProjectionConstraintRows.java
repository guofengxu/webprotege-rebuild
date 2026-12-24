package wprebuild.app.projection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.semanticweb.owlapi.model.AxiomType;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLClassExpression;
import org.semanticweb.owlapi.model.OWLDataExactCardinality;
import org.semanticweb.owlapi.model.OWLDataMaxCardinality;
import org.semanticweb.owlapi.model.OWLDataMinCardinality;
import org.semanticweb.owlapi.model.OWLDataOneOf;
import org.semanticweb.owlapi.model.OWLDataPropertyRangeAxiom;
import org.semanticweb.owlapi.model.OWLDataRange;
import org.semanticweb.owlapi.model.OWLDataSomeValuesFrom;
import org.semanticweb.owlapi.model.OWLDatatype;
import org.semanticweb.owlapi.model.OWLDatatypeDefinitionAxiom;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLEquivalentClassesAxiom;
import org.semanticweb.owlapi.model.OWLIndividual;
import org.semanticweb.owlapi.model.OWLLiteral;
import org.semanticweb.owlapi.model.OWLNamedIndividual;
import org.semanticweb.owlapi.model.OWLObjectExactCardinality;
import org.semanticweb.owlapi.model.OWLObjectMaxCardinality;
import org.semanticweb.owlapi.model.OWLObjectMinCardinality;
import org.semanticweb.owlapi.model.OWLObjectOneOf;
import org.semanticweb.owlapi.model.OWLObjectPropertyExpression;
import org.semanticweb.owlapi.model.OWLObjectSomeValuesFrom;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;
import wprebuild.app.projection.ProjectionSnapshot.EnumerationMemberRow;
import wprebuild.app.projection.ProjectionSnapshot.FunctionalPropertyRow;
import wprebuild.app.projection.ProjectionSnapshot.RestrictionRow;
import wprebuild.kernel.ontology.ProjectOntologies;

/** In-memory extraction of ADR-016 §2 constraint rows. Does not write to the database. */
final class ProjectionConstraintRows {

    private static final String OBJECT_PROPERTY = "OBJECT_PROPERTY";

    private static final String DATA_PROPERTY = "DATA_PROPERTY";

    private static final String CLASS = "CLASS";

    private static final String DATATYPE = "DATATYPE";

    private static final String INDIVIDUAL = "INDIVIDUAL";

    private static final String LITERAL = "LITERAL";

    private static final Comparator<String> NULLS_FIRST_STRING = Comparator.nullsFirst(String::compareTo);

    private static final Comparator<Integer> NULLS_FIRST_INT = Comparator.nullsFirst(Integer::compareTo);

    private static final Comparator<RestrictionRow> RESTRICTION_ORDER = Comparator.comparing(RestrictionRow::classIri)
            .thenComparing(RestrictionRow::propertyIri)
            .thenComparing(RestrictionRow::minCount, NULLS_FIRST_INT)
            .thenComparing(RestrictionRow::maxCount, NULLS_FIRST_INT)
            .thenComparing(RestrictionRow::fillerIri, NULLS_FIRST_STRING);

    private static final Comparator<FunctionalPropertyRow> FUNCTIONAL_ORDER =
            Comparator.comparing(FunctionalPropertyRow::propertyIri).thenComparing(FunctionalPropertyRow::propertyKind);

    private static final Comparator<EnumerationMemberRow> ENUMERATION_ORDER = Comparator.comparing(
                    EnumerationMemberRow::ownerIri)
            .thenComparing(EnumerationMemberRow::enumerationNo)
            .thenComparing(EnumerationMemberRow::memberKind)
            .thenComparing(EnumerationMemberRow::member)
            .thenComparing(EnumerationMemberRow::datatypeIri, NULLS_FIRST_STRING);

    private static final Comparator<Member> MEMBER_ORDER = Comparator.comparing(Member::memberKind)
            .thenComparing(Member::member)
            .thenComparing(Member::datatypeIri, NULLS_FIRST_STRING);

    private static final Comparator<PendingEnum> ENUM_AXIOM_ORDER = (left, right) -> {
        List<Member> a = left.members().stream().sorted(MEMBER_ORDER).toList();
        List<Member> b = right.members().stream().sorted(MEMBER_ORDER).toList();
        int n = Math.min(a.size(), b.size());
        for (int i = 0; i < n; i++) {
            int cmp = MEMBER_ORDER.compare(a.get(i), b.get(i));
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(a.size(), b.size());
    };

    private ProjectionConstraintRows() {}

    static void collect(
            ProjectOntologies ontologies,
            Set<IRI> subjects,
            List<RestrictionRow> restrictions,
            List<FunctionalPropertyRow> functional,
            List<EnumerationMemberRow> enumerations) {
        Objects.requireNonNull(ontologies, "ontologies");
        Objects.requireNonNull(subjects, "subjects");
        Objects.requireNonNull(restrictions, "restrictions");
        Objects.requireNonNull(functional, "functional");
        Objects.requireNonNull(enumerations, "enumerations");

        Set<RestrictionRow> restrictionSet = new LinkedHashSet<>();
        ontologies
                .axiomsOfType(AxiomType.SUBCLASS_OF)
                .forEach(axiom -> collectSubClass(axiom, subjects, restrictionSet));

        Set<FunctionalPropertyRow> functionalSet = new LinkedHashSet<>();
        collectFunctional(ontologies, subjects, functionalSet);

        List<PendingEnum> pending = new ArrayList<>();
        ontologies.axiomsOfType(AxiomType.SUBCLASS_OF).forEach(axiom -> collectSubClassEnum(axiom, subjects, pending));
        ontologies
                .axiomsOfType(AxiomType.EQUIVALENT_CLASSES)
                .forEach(axiom -> collectEquivalentEnum(axiom, subjects, pending));
        ontologies
                .axiomsOfType(AxiomType.DATA_PROPERTY_RANGE)
                .forEach(axiom -> collectDataRangeEnum(axiom, subjects, pending));
        ontologies
                .axiomsOfType(AxiomType.DATATYPE_DEFINITION)
                .forEach(axiom -> collectDatatypeEnum(axiom, subjects, pending));

        restrictions.addAll(sorted(restrictionSet, RESTRICTION_ORDER));
        functional.addAll(sorted(functionalSet, FUNCTIONAL_ORDER));
        enumerations.addAll(numberAndSort(pending));
    }

    private static void collectSubClass(OWLSubClassOfAxiom axiom, Set<IRI> subjects, Set<RestrictionRow> out) {
        if (!(axiom.getSubClass() instanceof OWLClass subclass) || subclass.isOWLThing()) {
            return;
        }
        if (!subjects.contains(subclass.getIRI())) {
            return;
        }
        restriction(iri(subclass), axiom.getSuperClass()).ifPresent(out::add);
    }

    private static Optional<RestrictionRow> restriction(String classIri, OWLClassExpression superClass) {
        return switch (superClass) {
            case OWLObjectSomeValuesFrom some ->
                objectRestriction(classIri, some.getProperty(), 1, null, some.getFiller());
            case OWLObjectMinCardinality min ->
                min.getCardinality() == 0
                        ? Optional.empty()
                        : objectRestriction(classIri, min.getProperty(), min.getCardinality(), null, min.getFiller());
            case OWLObjectMaxCardinality max ->
                objectRestriction(classIri, max.getProperty(), null, max.getCardinality(), max.getFiller());
            case OWLObjectExactCardinality exact -> objectExact(classIri, exact);
            case OWLDataSomeValuesFrom some ->
                dataRestriction(classIri, iri(some.getProperty().asOWLDataProperty()), 1, null, some.getFiller());
            case OWLDataMinCardinality min ->
                min.getCardinality() == 0
                        ? Optional.empty()
                        : dataRestriction(
                                classIri,
                                iri(min.getProperty().asOWLDataProperty()),
                                min.getCardinality(),
                                null,
                                min.getFiller());
            case OWLDataMaxCardinality max ->
                dataRestriction(
                        classIri,
                        iri(max.getProperty().asOWLDataProperty()),
                        null,
                        max.getCardinality(),
                        max.getFiller());
            case OWLDataExactCardinality exact -> dataExact(classIri, exact);
            default -> Optional.empty();
        };
    }

    private static Optional<RestrictionRow> objectExact(String classIri, OWLObjectExactCardinality exact) {
        int n = exact.getCardinality();
        Integer min = n == 0 ? null : n;
        return objectRestriction(classIri, exact.getProperty(), min, n, exact.getFiller());
    }

    private static Optional<RestrictionRow> dataExact(String classIri, OWLDataExactCardinality exact) {
        int n = exact.getCardinality();
        Integer min = n == 0 ? null : n;
        return dataRestriction(classIri, iri(exact.getProperty().asOWLDataProperty()), min, n, exact.getFiller());
    }

    private static Optional<RestrictionRow> objectRestriction(
            String classIri,
            OWLObjectPropertyExpression property,
            Integer minCount,
            Integer maxCount,
            OWLClassExpression filler) {
        if (property.isAnonymous()) {
            return Optional.empty();
        }
        Filler parsed = objectFiller(filler);
        if (parsed.skip()) {
            return Optional.empty();
        }
        return Optional.of(new RestrictionRow(
                classIri, iri(property.asOWLObjectProperty()), OBJECT_PROPERTY, minCount, maxCount, parsed.iri()));
    }

    private static Filler objectFiller(OWLClassExpression filler) {
        if (!(filler instanceof OWLClass named)) {
            return Filler.SKIP;
        }
        if (named.isOWLThing()) {
            return Filler.unqualified();
        }
        return Filler.named(named.getIRI().toString());
    }

    private static Optional<RestrictionRow> dataRestriction(
            String classIri, String propertyIri, Integer minCount, Integer maxCount, OWLDataRange filler) {
        Filler parsed = dataFiller(filler);
        if (parsed.skip()) {
            return Optional.empty();
        }
        return Optional.of(new RestrictionRow(classIri, propertyIri, DATA_PROPERTY, minCount, maxCount, parsed.iri()));
    }

    private static Filler dataFiller(OWLDataRange filler) {
        if (!(filler instanceof OWLDatatype datatype)) {
            return Filler.SKIP;
        }
        if (datatype.isTopDatatype()) {
            return Filler.unqualified();
        }
        return Filler.named(datatype.getIRI().toString());
    }

    private static void collectFunctional(
            ProjectOntologies ontologies, Set<IRI> subjects, Set<FunctionalPropertyRow> out) {
        ontologies.axiomsOfType(AxiomType.FUNCTIONAL_OBJECT_PROPERTY).forEach(axiom -> {
            if (axiom.getProperty().isAnonymous()) {
                return;
            }
            IRI propertyIri = axiom.getProperty().asOWLObjectProperty().getIRI();
            if (subjects.contains(propertyIri)) {
                out.add(new FunctionalPropertyRow(propertyIri.toString(), OBJECT_PROPERTY));
            }
        });
        ontologies.axiomsOfType(AxiomType.FUNCTIONAL_DATA_PROPERTY).forEach(axiom -> {
            IRI propertyIri = axiom.getProperty().asOWLDataProperty().getIRI();
            if (subjects.contains(propertyIri)) {
                out.add(new FunctionalPropertyRow(propertyIri.toString(), DATA_PROPERTY));
            }
        });
    }

    private static void collectSubClassEnum(OWLSubClassOfAxiom axiom, Set<IRI> subjects, List<PendingEnum> pending) {
        if (!(axiom.getSubClass() instanceof OWLClass subclass)) {
            return;
        }
        if (!subjects.contains(subclass.getIRI())) {
            return;
        }
        if (axiom.getSuperClass() instanceof OWLObjectOneOf oneOf) {
            addObjectOneOf(iri(subclass), oneOf, pending);
        }
    }

    private static void collectEquivalentEnum(
            OWLEquivalentClassesAxiom axiom, Set<IRI> subjects, List<PendingEnum> pending) {
        List<OWLClassExpression> operands = axiom.getClassExpressions().stream().toList();
        if (operands.size() != 2) {
            return;
        }
        OWLClass named = null;
        OWLObjectOneOf oneOf = null;
        for (OWLClassExpression expression : operands) {
            if (expression instanceof OWLClass cls && named == null) {
                named = cls;
            } else if (expression instanceof OWLObjectOneOf objectOneOf && oneOf == null) {
                oneOf = objectOneOf;
            } else {
                return;
            }
        }
        if (named == null || oneOf == null || !subjects.contains(named.getIRI())) {
            return;
        }
        addObjectOneOf(iri(named), oneOf, pending);
    }

    private static void collectDataRangeEnum(
            OWLDataPropertyRangeAxiom axiom, Set<IRI> subjects, List<PendingEnum> pending) {
        IRI propertyIri = axiom.getProperty().asOWLDataProperty().getIRI();
        if (!subjects.contains(propertyIri)) {
            return;
        }
        if (axiom.getRange() instanceof OWLDataOneOf oneOf) {
            addDataOneOf(propertyIri.toString(), DATA_PROPERTY, oneOf, pending);
        }
    }

    private static void collectDatatypeEnum(
            OWLDatatypeDefinitionAxiom axiom, Set<IRI> subjects, List<PendingEnum> pending) {
        IRI datatypeIri = axiom.getDatatype().getIRI();
        if (!subjects.contains(datatypeIri)) {
            return;
        }
        if (axiom.getDataRange() instanceof OWLDataOneOf oneOf) {
            addDataOneOf(datatypeIri.toString(), DATATYPE, oneOf, pending);
        }
    }

    private static void addObjectOneOf(String ownerIri, OWLObjectOneOf oneOf, List<PendingEnum> pending) {
        List<Member> members = new ArrayList<>();
        for (OWLIndividual individual : oneOf.getIndividuals()) {
            if (!(individual instanceof OWLNamedIndividual named) || individual.isAnonymous()) {
                return;
            }
            members.add(new Member(INDIVIDUAL, named.getIRI().toString(), null));
        }
        if (members.isEmpty()) {
            return;
        }
        pending.add(new PendingEnum(ownerIri, CLASS, members));
    }

    private static void addDataOneOf(String ownerIri, String ownerKind, OWLDataOneOf oneOf, List<PendingEnum> pending) {
        List<Member> members = new ArrayList<>();
        for (OWLLiteral literal : oneOf.getValues()) {
            members.add(new Member(
                    LITERAL,
                    literal.getLiteral(),
                    literal.getDatatype().getIRI().toString()));
        }
        if (members.isEmpty()) {
            return;
        }
        pending.add(new PendingEnum(ownerIri, ownerKind, members));
    }

    private static List<EnumerationMemberRow> numberAndSort(List<PendingEnum> pending) {
        Map<Owner, List<PendingEnum>> byOwner = new LinkedHashMap<>();
        for (PendingEnum item : pending) {
            byOwner.computeIfAbsent(new Owner(item.ownerIri(), item.ownerKind()), key -> new ArrayList<>())
                    .add(item);
        }
        Set<EnumerationMemberRow> rows = new LinkedHashSet<>();
        for (List<PendingEnum> axioms : byOwner.values()) {
            axioms.sort(ENUM_AXIOM_ORDER);
            int enumerationNo = 1;
            for (PendingEnum axiom : axioms) {
                for (Member member : axiom.members()) {
                    rows.add(new EnumerationMemberRow(
                            axiom.ownerIri(),
                            axiom.ownerKind(),
                            enumerationNo,
                            member.memberKind(),
                            member.member(),
                            member.datatypeIri()));
                }
                enumerationNo++;
            }
        }
        return sorted(rows, ENUMERATION_ORDER);
    }

    private static <T> List<T> sorted(Set<T> values, Comparator<T> order) {
        List<T> list = new ArrayList<>(values);
        list.sort(order);
        return list;
    }

    private static String iri(OWLEntity entity) {
        return entity.getIRI().toString();
    }

    private record Filler(boolean skip, String iri) {
        static final Filler SKIP = new Filler(true, null);

        static Filler unqualified() {
            return new Filler(false, null);
        }

        static Filler named(String iri) {
            return new Filler(false, iri);
        }
    }

    private record Owner(String iri, String kind) {}

    private record Member(String memberKind, String member, String datatypeIri) {}

    private record PendingEnum(String ownerIri, String ownerKind, List<Member> members) {
        PendingEnum {
            members = List.copyOf(members);
        }
    }
}
