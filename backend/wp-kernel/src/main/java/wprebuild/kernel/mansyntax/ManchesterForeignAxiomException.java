package wprebuild.kernel.mansyntax;

import java.util.Objects;
import org.semanticweb.owlapi.model.OWLAxiom;

/**
 * Parsed text contains an axiom that would not appear in the subject's Frame (BS-27).
 *
 * <p>Mapped by the app layer to HTTP 400 {@code MANCHESTER_FOREIGN_AXIOM}.
 */
public final class ManchesterForeignAxiomException extends RuntimeException {

    public static final String CODE = "MANCHESTER_FOREIGN_AXIOM";

    private final OWLAxiom axiom;

    private final String renderedText;

    public ManchesterForeignAxiomException(OWLAxiom axiom, String renderedText) {
        super("manchester frame contains an axiom that is not about the subject: "
                + Objects.requireNonNull(renderedText, "rendered text"));
        this.axiom = Objects.requireNonNull(axiom, "axiom");
        this.renderedText = renderedText;
    }

    public OWLAxiom axiom() {
        return axiom;
    }

    public String renderedText() {
        return renderedText;
    }

    public String code() {
        return CODE;
    }
}
