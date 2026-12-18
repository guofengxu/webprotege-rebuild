package wprebuild.app.ontology;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;

/**
 * Outcome of a Manchester Frame check. {@code ERROR} carries either {@code error} or
 * {@code foreignAxiom}, never both (BS-27).
 *
 * <p>GateGuard facts: returned by CheckManchesterFrameHandler and ManchesterFrameController; Glob
 * found none; no data files; user asked {@code 完成P7-05-manchester-frame-read-api}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(
        name = "CheckManchesterFrameResult",
        requiredProperties = {"result"})
public record CheckManchesterFrameResult(Status result, ManchesterSyntaxErrorBody error, String foreignAxiom) {

    public enum Status {
        UNCHANGED,
        CHANGED,
        ERROR
    }

    public CheckManchesterFrameResult {
        Objects.requireNonNull(result, "result");
        if (result == Status.ERROR) {
            if ((error == null) == (foreignAxiom == null)) {
                throw new IllegalArgumentException("ERROR must carry either a syntax error or a foreign axiom");
            }
        } else if (error != null || foreignAxiom != null) {
            throw new IllegalArgumentException(result + " must not carry an error payload");
        }
    }

    public static CheckManchesterFrameResult unchanged() {
        return new CheckManchesterFrameResult(Status.UNCHANGED, null, null);
    }

    public static CheckManchesterFrameResult changed() {
        return new CheckManchesterFrameResult(Status.CHANGED, null, null);
    }

    public static CheckManchesterFrameResult syntaxError(ManchesterSyntaxErrorBody error) {
        return new CheckManchesterFrameResult(Status.ERROR, Objects.requireNonNull(error, "error"), null);
    }

    public static CheckManchesterFrameResult foreignAxiom(String renderedText) {
        return new CheckManchesterFrameResult(
                Status.ERROR, null, Objects.requireNonNull(renderedText, "foreign axiom"));
    }
}
