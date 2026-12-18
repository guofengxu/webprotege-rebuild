package wprebuild.app.ontology;

import java.util.Objects;

/**
 * Manchester parse failure after the save handler has resolved BS-29 fields against the project
 * runtime (display names, children, deprecated).
 *
 * <p>GateGuard facts: thrown by UpdateManchesterFrameHandler; mapped by ProblemDetailsAdvice;
 * Glob found ManchesterSyntaxException and ManchesterSyntaxErrorBody; no data files; user asked
 * {@code 完成任务卡 P7-06-manchester-frame-save-api}.
 */
public final class ManchesterSyntaxProblemException extends RuntimeException {

    public static final String CODE = "MANCHESTER_SYNTAX_ERROR";

    private final ManchesterSyntaxErrorBody error;

    public ManchesterSyntaxProblemException(ManchesterSyntaxErrorBody error) {
        super(Objects.requireNonNull(error, "error").message());
        this.error = error;
    }

    public ManchesterSyntaxErrorBody error() {
        return error;
    }

    public String code() {
        return CODE;
    }
}
