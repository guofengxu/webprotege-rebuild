package wprebuild.app.ontology;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * JSON body of {@code POST /api/projects/{id}/frames/manchester/check}.
 *
 * <p>GateGuard facts: bound by ManchesterFrameController.check; Glob found UpdateClassFrame.Request;
 * no data files; user asked {@code 完成P7-05-manchester-frame-read-api}.
 */
@Schema(
        name = "CheckManchesterFrameRequest",
        requiredProperties = {"to"})
public record CheckManchesterFrameRequest(
        @Schema(maxLength = CheckManchesterFrame.MAX_TO_CHARS)
        String to,

        List<FreshEntityRequestBody> freshEntities,
        String lang) {}
