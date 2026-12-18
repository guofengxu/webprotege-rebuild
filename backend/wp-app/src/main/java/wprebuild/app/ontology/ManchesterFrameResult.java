package wprebuild.app.ontology;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;
import wprebuild.app.ontology.dto.EntityNode;
import wprebuild.kernel.id.RevisionNumber;

/**
 * Manchester Frame text for one entity, plus the project head (BS-25).
 *
 * <p>GateGuard facts: returned by GetManchesterFrameHandler and ManchesterFrameController; Glob
 * found EntityFormsResult / UpdatedFrame; no data files; user asked
 * {@code 完成P7-05-manchester-frame-read-api}.
 */
@Schema(
        name = "ManchesterFrameResult",
        requiredProperties = {"subject", "text", "tooLarge", "revision"})
public record ManchesterFrameResult(EntityNode subject, String text, boolean tooLarge, long revision) {

    public ManchesterFrameResult {
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(text, "text");
    }

    public static ManchesterFrameResult of(EntityNode subject, String text, boolean tooLarge, RevisionNumber revision) {
        return new ManchesterFrameResult(
                subject,
                text,
                tooLarge,
                Objects.requireNonNull(revision, "revision").value());
    }
}
