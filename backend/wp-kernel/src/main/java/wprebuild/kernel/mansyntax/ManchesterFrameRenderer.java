package wprebuild.kernel.mansyntax;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.manchestersyntax.renderer.ManchesterOWLSyntaxFrameRenderer;
import org.semanticweb.owlapi.manchestersyntax.renderer.ManchesterOWLSyntaxOWLObjectRendererImpl;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.MissingImportHandlingStrategy;
import org.semanticweb.owlapi.model.OWLAnnotationAssertionAxiom;
import org.semanticweb.owlapi.model.OWLAnnotationPropertyDomainAxiom;
import org.semanticweb.owlapi.model.OWLAnnotationPropertyRangeAxiom;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLClassAssertionAxiom;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLDeclarationAxiom;
import org.semanticweb.owlapi.model.OWLDifferentIndividualsAxiom;
import org.semanticweb.owlapi.model.OWLDisjointClassesAxiom;
import org.semanticweb.owlapi.model.OWLDisjointUnionAxiom;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLEquivalentClassesAxiom;
import org.semanticweb.owlapi.model.OWLHasKeyAxiom;
import org.semanticweb.owlapi.model.OWLNaryPropertyAxiom;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;
import org.semanticweb.owlapi.model.OWLOntologyFactory;
import org.semanticweb.owlapi.model.OWLOntologyManager;
import org.semanticweb.owlapi.model.OWLPropertyAssertionAxiom;
import org.semanticweb.owlapi.model.OWLRuntimeException;
import org.semanticweb.owlapi.model.OWLSameIndividualAxiom;
import org.semanticweb.owlapi.model.OWLSubAnnotationPropertyOfAxiom;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;
import org.semanticweb.owlapi.model.OWLSubDataPropertyOfAxiom;
import org.semanticweb.owlapi.model.OWLSubObjectPropertyOfAxiom;
import org.semanticweb.owlapi.model.OWLSubPropertyChainOfAxiom;
import org.semanticweb.owlapi.model.OWLUnaryPropertyAxiom;
import uk.ac.manchester.cs.owl.owlapi.OWLOntologyFactoryImpl;
import uk.ac.manchester.cs.owl.owlapi.OWLOntologyManagerImpl;
import uk.ac.manchester.cs.owl.owlapi.concurrent.NonConcurrentOWLOntologyBuilder;
import wprebuild.kernel.ontology.ProjectOntologies;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * Renders an entity Frame as Manchester text (BS-25). Candidate axioms are copied into a temporary
 * view ontology after a Frame-position pre-filter so reverse and nested mentions are not copied.
 */
public final class ManchesterFrameRenderer {

    public record RenderedFrame(String text, Set<OWLAxiom> axioms, boolean tooLarge) {
        public RenderedFrame {
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(axioms, "axioms");
            axioms = Set.copyOf(axioms);
            tooLarge = text.length() > TOO_LARGE;
        }
    }

    private static final int TOO_LARGE = 200_000;

    private static final Set<EntityType<?>> SUPPORTED = Set.of(
            EntityType.CLASS,
            EntityType.OBJECT_PROPERTY,
            EntityType.DATA_PROPERTY,
            EntityType.ANNOTATION_PROPERTY,
            EntityType.NAMED_INDIVIDUAL);

    private static final OWLOntologyFactory MEMORY_FACTORY =
            new OWLOntologyFactoryImpl(new NonConcurrentOWLOntologyBuilder());

    private int lastCopiedIntoView;

    public RenderedFrame render(ProjectOntologies ontologies, DisplayNameView names, OWLEntity subject) {
        Objects.requireNonNull(ontologies, "ontologies");
        Objects.requireNonNull(names, "names");
        Objects.requireNonNull(subject, "subject");
        requireSupported(subject);
        Set<OWLAxiom> copied = prefiltered(ontologies, subject);
        lastCopiedIntoView = copied.size();
        return write(copied, subject, names, ontologies.dataFactory());
    }

    /**
     * Puts {@code axioms} plus the subject's declaration into a view ontology and returns
     * {@code writeFrame} (BS-27).
     */
    public Set<OWLAxiom> framed(Collection<OWLAxiom> axioms, OWLEntity subject, DisplayNameView names) {
        Objects.requireNonNull(axioms, "axioms");
        axioms.forEach(axiom -> Objects.requireNonNull(axiom, "axiom"));
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(names, "names");
        requireSupported(subject);
        OWLDataFactory data = OWLManager.getOWLDataFactory();
        Set<OWLAxiom> copied = new LinkedHashSet<>(axioms);
        copied.add(data.getOWLDeclarationAxiom(subject));
        return write(copied, subject, names, data).axioms();
    }

    public String renderAxiom(OWLAxiom axiom, DisplayNameView names) {
        Objects.requireNonNull(axiom, "axiom");
        Objects.requireNonNull(names, "names");
        ManchesterOWLSyntaxOWLObjectRendererImpl renderer = new ManchesterOWLSyntaxOWLObjectRendererImpl();
        renderer.setShortFormProvider(new ManchesterNames(names));
        return renderer.render(axiom);
    }

    int lastCopiedIntoView() {
        return lastCopiedIntoView;
    }

    private static void requireSupported(OWLEntity subject) {
        EntityType<?> type = subject.getEntityType();
        if (!SUPPORTED.contains(type)) {
            throw new IllegalArgumentException("Manchester frame subject type is not supported: " + type);
        }
    }

    private static Set<OWLAxiom> prefiltered(ProjectOntologies ontologies, OWLEntity subject) {
        Set<OWLAxiom> copied = new LinkedHashSet<>();
        ontologies
                .referencingAxioms(subject)
                .filter(axiom -> inFrame(axiom, subject))
                .forEach(copied::add);
        ontologies.annotationAssertions(subject.getIRI()).forEach(copied::add);
        copied.add(ontologies.dataFactory().getOWLDeclarationAxiom(subject));
        return copied;
    }

    private static boolean inFrame(OWLAxiom axiom, OWLEntity subject) {
        return switch (axiom) {
            case OWLDeclarationAxiom declaration -> declaration.getEntity().equals(subject);
            case OWLAnnotationAssertionAxiom annotation ->
                annotation.getSubject().equals(subject.getIRI());
            case OWLSubClassOfAxiom sub
            when subject.isOWLClass() -> sub.getSubClass().equals(subject);
            case OWLEquivalentClassesAxiom equivalent
            when subject.isOWLClass() -> equivalent.contains(subject.asOWLClass());
            case OWLDisjointClassesAxiom disjoint when subject.isOWLClass() -> disjoint.contains(subject.asOWLClass());
            case OWLDisjointUnionAxiom union
            when subject.isOWLClass() ->
                union.getOWLClass().equals(subject) || union.classExpressions().anyMatch(subject::equals);
            case OWLHasKeyAxiom key
            when subject.isOWLClass() -> key.getClassExpression().equals(subject);
            case OWLSubObjectPropertyOfAxiom sub
            when subject.isOWLObjectProperty() -> sub.getSubProperty().equals(subject);
            case OWLSubDataPropertyOfAxiom sub
            when subject.isOWLDataProperty() -> sub.getSubProperty().equals(subject);
            case OWLSubAnnotationPropertyOfAxiom sub
            when subject.isOWLAnnotationProperty() -> sub.getSubProperty().equals(subject);
            case OWLAnnotationPropertyDomainAxiom domain
            when subject.isOWLAnnotationProperty() -> domain.getProperty().equals(subject);
            case OWLAnnotationPropertyRangeAxiom range
            when subject.isOWLAnnotationProperty() -> range.getProperty().equals(subject);
            case OWLSubPropertyChainOfAxiom chain
            when subject.isOWLObjectProperty() -> chain.getSuperProperty().equals(subject);
            case OWLNaryPropertyAxiom<?> nary -> nary.getProperties().contains(subject);
            case OWLUnaryPropertyAxiom<?> unary -> unary.getProperty().equals(subject);
            case OWLClassAssertionAxiom assertion
            when subject.isOWLNamedIndividual() -> assertion.getIndividual().equals(subject);
            case OWLPropertyAssertionAxiom<?, ?> assertion
            when subject.isOWLNamedIndividual() -> assertion.getSubject().equals(subject);
            case OWLSameIndividualAxiom same
            when subject.isOWLNamedIndividual() -> same.getIndividuals().contains(subject);
            case OWLDifferentIndividualsAxiom different
            when subject.isOWLNamedIndividual() -> different.getIndividuals().contains(subject);
            default -> false;
        };
    }

    private static RenderedFrame write(
            Set<OWLAxiom> axioms, OWLEntity subject, DisplayNameView names, OWLDataFactory data) {
        OWLOntology view = viewOntology(data, axioms);
        try {
            StringWriter writer = new StringWriter();
            ManchesterOWLSyntaxFrameRenderer frameRenderer =
                    new ManchesterOWLSyntaxFrameRenderer(view, writer, new ManchesterNames(names));
            frameRenderer.setRenderExtensions(false);
            Set<OWLAxiom> written = Set.copyOf(new HashSet<>(frameRenderer.writeFrame(subject)));
            String text = normalize(writer.toString());
            return new RenderedFrame(text, written, text.length() > TOO_LARGE);
        } finally {
            view.getOWLOntologyManager().removeOntology(view);
        }
    }

    private static OWLOntology viewOntology(OWLDataFactory data, Set<OWLAxiom> axioms) {
        OWLOntologyManager manager = new OWLOntologyManagerImpl(data, new ReentrantReadWriteLock());
        manager.getOntologyFactories().add(MEMORY_FACTORY);
        manager.getOntologyConfigurator().setMissingImportHandlingStrategy(MissingImportHandlingStrategy.SILENT);
        try {
            OWLOntology ontology = manager.createOntology();
            ontology.addAxioms(axioms);
            return ontology;
        } catch (OWLOntologyCreationException ex) {
            throw new OWLRuntimeException(ex);
        }
    }

    private static String normalize(String text) {
        String[] lines = text.split("\n", -1);
        List<String> kept = new ArrayList<>();
        boolean pendingBlank = false;
        for (String line : lines) {
            String stripped = stripTrailing(line);
            if (stripped.isEmpty()) {
                if (!kept.isEmpty()) {
                    pendingBlank = true;
                }
                continue;
            }
            if (pendingBlank) {
                kept.add("");
                pendingBlank = false;
            }
            kept.add(stripped);
        }
        if (kept.isEmpty()) {
            return "\n";
        }
        return String.join("\n", kept) + "\n";
    }

    private static String stripTrailing(String line) {
        int end = line.length();
        while (end > 0 && Character.isWhitespace(line.charAt(end - 1))) {
            end--;
        }
        return line.substring(0, end);
    }
}
