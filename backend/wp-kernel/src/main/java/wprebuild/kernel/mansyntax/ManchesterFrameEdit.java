package wprebuild.kernel.mansyntax;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.semanticweb.owlapi.model.OWLEntity;

/**
 * One Manchester Frame save: the loaded text, the edited text, and optional fresh entities (BS-27).
 */
public record ManchesterFrameEdit(
        OWLEntity subject,
        String from,
        String to,
        List<FreshEntityRequest> fresh,
        Optional<String> message,
        String langTag) {

    private static final int MAX_FRAME_CHARS = 200_000;

    private static final int MAX_MESSAGE_CHARS = 1_000;

    public ManchesterFrameEdit {
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(fresh, "fresh");
        fresh.forEach(request -> Objects.requireNonNull(request, "fresh entity"));
        fresh = List.copyOf(fresh);
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(langTag, "lang tag");
        if (from.length() > MAX_FRAME_CHARS) {
            throw new IllegalArgumentException("from exceeds " + MAX_FRAME_CHARS + " characters");
        }
        if (to.length() > MAX_FRAME_CHARS) {
            throw new IllegalArgumentException("to exceeds " + MAX_FRAME_CHARS + " characters");
        }
        if (message.isPresent() && message.orElseThrow().length() > MAX_MESSAGE_CHARS) {
            throw new IllegalArgumentException("message exceeds " + MAX_MESSAGE_CHARS + " characters");
        }
        Set<String> names = new HashSet<>();
        for (FreshEntityRequest request : fresh) {
            if (!names.add(request.name())) {
                throw new IllegalArgumentException("duplicate fresh entity name: " + request.name());
            }
        }
    }
}
