package wprebuild.app.ontology;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Objects;
import org.semanticweb.owlapi.model.EntityType;
import wprebuild.app.ontology.dto.EntityNode;
import wprebuild.kernel.mansyntax.ManchesterSyntaxError;

/**
 * BS-29 parse-error fields returned by a Manchester Frame check.
 *
 * <p>GateGuard facts: nested in CheckManchesterFrameResult; mapped by CheckManchesterFrameHandler;
 * Glob found kernel ManchesterSyntaxError; no data files; user asked
 * {@code 完成P7-05-manchester-frame-read-api}.
 */
@Schema(
        name = "ManchesterSyntaxErrorBody",
        requiredProperties = {
            "line",
            "column",
            "offset",
            "expectedEntityTypes",
            "expectedKeywords",
            "ambiguousEntities",
            "ontologyLocator",
            "message"
        })
public record ManchesterSyntaxErrorBody(
        int line,
        int column,
        int offset,
        String token,
        List<String> expectedEntityTypes,
        List<String> expectedKeywords,
        List<EntityNode> ambiguousEntities,
        boolean ontologyLocator,
        String message) {

    public ManchesterSyntaxErrorBody {
        expectedEntityTypes = List.copyOf(Objects.requireNonNull(expectedEntityTypes, "expected entity types"));
        expectedKeywords = List.copyOf(Objects.requireNonNull(expectedKeywords, "expected keywords"));
        ambiguousEntities = List.copyOf(Objects.requireNonNull(ambiguousEntities, "ambiguous entities"));
        Objects.requireNonNull(message, "message");
    }

    public static ManchesterSyntaxErrorBody from(ManchesterSyntaxError error, List<EntityNode> ambiguous) {
        Objects.requireNonNull(error, "error");
        List<String> types = error.expectedEntityTypes().stream()
                .map(ManchesterSyntaxErrorBody::apiName)
                .toList();
        return new ManchesterSyntaxErrorBody(
                error.line(),
                error.column(),
                error.offset(),
                error.token().orElse(null),
                types,
                error.expectedKeywords(),
                ambiguous,
                error.ontologyLocator(),
                error.message());
    }

    public static String apiName(EntityType<?> type) {
        Objects.requireNonNull(type, "entity type");
        if (EntityType.CLASS.equals(type)) {
            return "CLASS";
        }
        if (EntityType.OBJECT_PROPERTY.equals(type)) {
            return "OBJECT_PROPERTY";
        }
        if (EntityType.DATA_PROPERTY.equals(type)) {
            return "DATA_PROPERTY";
        }
        if (EntityType.ANNOTATION_PROPERTY.equals(type)) {
            return "ANNOTATION_PROPERTY";
        }
        if (EntityType.NAMED_INDIVIDUAL.equals(type)) {
            return "NAMED_INDIVIDUAL";
        }
        if (EntityType.DATATYPE.equals(type)) {
            return "DATATYPE";
        }
        throw new IllegalArgumentException("unsupported entity type: " + type.getPrintName());
    }
}
