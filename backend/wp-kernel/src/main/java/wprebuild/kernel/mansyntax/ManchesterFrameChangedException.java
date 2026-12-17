package wprebuild.kernel.mansyntax;

/**
 * The loaded Frame no longer matches the current Frame axioms (BS-28).
 *
 * <p>Mapped by the app layer to HTTP 409 {@code FRAME_CHANGED}.
 */
public final class ManchesterFrameChangedException extends RuntimeException {

    public static final String CODE = "FRAME_CHANGED";

    public ManchesterFrameChangedException() {
        super("manchester frame changed since it was loaded");
    }

    public String code() {
        return CODE;
    }
}
