package wprebuild.app.ontology;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * JSON body of {@code PUT /api/projects/{id}/frames/manchester}.
 *
 * <p>GateGuard facts: bound by ManchesterFrameController.update; Glob found
 * CheckManchesterFrameRequest and UpdateClassFrame.Request; no data files; user asked
 * {@code 完成任务卡 P7-06-manchester-frame-save-api}.
 */
@Schema(
        name = "UpdateManchesterFrameRequest",
        requiredProperties = {"from", "to"})
public record UpdateManchesterFrameRequest(
        @Schema(maxLength = UpdateManchesterFrame.MAX_FRAME_CHARS)
        String from,

        @Schema(maxLength = UpdateManchesterFrame.MAX_FRAME_CHARS)
        String to,

        List<FreshEntityRequestBody> freshEntities,

        @Schema(maxLength = UpdateManchesterFrame.MAX_MESSAGE_CHARS)
        String message,

        String lang) {}
