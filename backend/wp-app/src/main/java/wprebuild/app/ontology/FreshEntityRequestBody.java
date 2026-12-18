package wprebuild.app.ontology;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A name the client wants treated as a fresh entity while checking Manchester text (BS-26).
 *
 * <p>GateGuard facts: nested in CheckManchesterFrameRequest; converted by CheckManchesterFrameHandler
 * after request-layer checks; Glob found kernel FreshEntityRequest; no data files; user asked
 * {@code 完成P7-05-manchester-frame-read-api}.
 */
@Schema(
        name = "FreshEntityRequestBody",
        requiredProperties = {"name", "entityType"})
public record FreshEntityRequestBody(
        String name,

        @Schema(
                allowableValues = {
                    "CLASS",
                    "OBJECT_PROPERTY",
                    "DATA_PROPERTY",
                    "ANNOTATION_PROPERTY",
                    "NAMED_INDIVIDUAL"
                })
        String entityType) {}
