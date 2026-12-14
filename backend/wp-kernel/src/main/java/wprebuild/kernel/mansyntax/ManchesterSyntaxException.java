package wprebuild.kernel.mansyntax;

import java.util.Objects;

/**
 * Manchester parse failure with position and expected tokens (BS-29).
 */
public final class ManchesterSyntaxException extends RuntimeException {

    private final ManchesterSyntaxError error;

    public ManchesterSyntaxException(ManchesterSyntaxError error) {
        this(error, null);
    }

    public ManchesterSyntaxException(ManchesterSyntaxError error, Throwable cause) {
        super(Objects.requireNonNull(error, "error").message(), cause);
        this.error = error;
    }

    public ManchesterSyntaxError error() {
        return error;
    }
}
