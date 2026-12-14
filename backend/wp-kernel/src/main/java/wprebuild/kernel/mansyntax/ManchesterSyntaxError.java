package wprebuild.kernel.mansyntax;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.OWLEntity;

/**
 * Position and expected tokens of a Manchester parse failure (BS-29).
 */
public record ManchesterSyntaxError(
        int line,
        int column,
        int offset,
        Optional<String> token,
        List<EntityType<?>> expectedEntityTypes,
        List<String> expectedKeywords,
        List<OWLEntity> ambiguousEntities,
        boolean ontologyLocator,
        String message) {

    public ManchesterSyntaxError {
        if (line < 1) {
            throw new IllegalArgumentException("line must be at least 1: " + line);
        }
        if (column < 1) {
            throw new IllegalArgumentException("column must be at least 1: " + column);
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative: " + offset);
        }
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(expectedEntityTypes, "expected entity types");
        expectedEntityTypes.forEach(type -> Objects.requireNonNull(type, "expected entity type"));
        expectedEntityTypes = List.copyOf(expectedEntityTypes);
        Objects.requireNonNull(expectedKeywords, "expected keywords");
        expectedKeywords.forEach(keyword -> Objects.requireNonNull(keyword, "expected keyword"));
        expectedKeywords = List.copyOf(expectedKeywords);
        Objects.requireNonNull(ambiguousEntities, "ambiguous entities");
        ambiguousEntities.forEach(entity -> Objects.requireNonNull(entity, "ambiguous entity"));
        ambiguousEntities = List.copyOf(ambiguousEntities);
        Objects.requireNonNull(message, "message");
    }
}
