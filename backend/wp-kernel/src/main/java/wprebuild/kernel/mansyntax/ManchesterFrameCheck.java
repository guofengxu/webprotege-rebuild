package wprebuild.kernel.mansyntax;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLEntity;
import wprebuild.kernel.ontology.ProjectOntologies;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * Parses {@code to} against the current Frame without writing a revision or minting IRIs (BS-27).
 */
public final class ManchesterFrameCheck {

    private final ManchesterFrameRenderer renderer = new ManchesterFrameRenderer();

    private final ManchesterFrameParser parser = new ManchesterFrameParser();

    public CheckOutcome check(
            ProjectOntologies ontologies,
            DisplayNameView names,
            OWLEntity subject,
            String to,
            List<FreshEntityRequest> fresh,
            String langTag) {
        Objects.requireNonNull(ontologies, "ontologies");
        Objects.requireNonNull(names, "names");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(fresh, "fresh");
        Objects.requireNonNull(langTag, "lang tag");
        ManchesterFrameParser.ParsedFrame parsed;
        try {
            parsed = parser.parse(to, subject, ontologies, names, fresh, langTag);
        } catch (ManchesterSyntaxException ex) {
            return CheckOutcome.syntaxError(ex.error());
        }
        if (!parsed.foreign().isEmpty()) {
            OWLAxiom first = parsed.foreign().getFirst();
            return CheckOutcome.foreignAxiom(renderer.renderAxiom(first, names));
        }
        Set<OWLAxiom> current = ManchesterFrameChangeGenerator.withoutSubjectDeclaration(
                renderer.render(ontologies, names, subject).axioms(), subject);
        if (ManchesterFrameChangeGenerator.sameAxioms(parsed.axioms(), current)) {
            return CheckOutcome.unchanged();
        }
        return CheckOutcome.changed();
    }

    /**
     * Result of a Manchester Frame check. {@code ERROR} carries either a syntax error or a foreign
     * axiom rendering, never both.
     */
    public record CheckOutcome(Status status, Optional<ManchesterSyntaxError> error, Optional<String> foreignAxiom) {

        public enum Status {
            UNCHANGED,
            CHANGED,
            ERROR
        }

        public CheckOutcome {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(error, "error");
            Objects.requireNonNull(foreignAxiom, "foreign axiom");
            if (status == Status.ERROR) {
                if (error.isPresent() == foreignAxiom.isPresent()) {
                    throw new IllegalArgumentException("ERROR must carry either a syntax error or a foreign axiom");
                }
            } else if (error.isPresent() || foreignAxiom.isPresent()) {
                throw new IllegalArgumentException(status + " must not carry an error payload");
            }
        }

        public static CheckOutcome unchanged() {
            return new CheckOutcome(Status.UNCHANGED, Optional.empty(), Optional.empty());
        }

        public static CheckOutcome changed() {
            return new CheckOutcome(Status.CHANGED, Optional.empty(), Optional.empty());
        }

        public static CheckOutcome syntaxError(ManchesterSyntaxError error) {
            return new CheckOutcome(Status.ERROR, Optional.of(error), Optional.empty());
        }

        public static CheckOutcome foreignAxiom(String renderedText) {
            return new CheckOutcome(
                    Status.ERROR, Optional.empty(), Optional.of(Objects.requireNonNull(renderedText, "rendered text")));
        }
    }
}
