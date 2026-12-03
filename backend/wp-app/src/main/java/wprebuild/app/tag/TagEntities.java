package wprebuild.app.tag;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Named OWL entities accepted by the tag API (BS-23). Stored type names match {@code entity_tag};
 * REST uses the same uppercase tokens as watches and discussions. The tag module cannot depend on
 * OWL API.
 *
 * <p>GateGuard facts: called by GetEntityTags, UpdateEntityTags, TagViews, SetProjectTagsHandler;
 * Glob found WatchNamedEntities in watch (tag cannot depend on ontology); no data files; user asked
 * {@code 完成下一个任务卡}.
 */
public final class TagEntities {

    private static final Map<String, String> API_TO_STORED = Map.of(
            "CLASS", "Class",
            "OBJECT_PROPERTY", "ObjectProperty",
            "DATA_PROPERTY", "DataProperty",
            "ANNOTATION_PROPERTY", "AnnotationProperty",
            "NAMED_INDIVIDUAL", "NamedIndividual",
            "DATATYPE", "Datatype");

    private static final Map<String, String> STORED_TO_API = Map.of(
            "Class", "CLASS",
            "ObjectProperty", "OBJECT_PROPERTY",
            "DataProperty", "DATA_PROPERTY",
            "AnnotationProperty", "ANNOTATION_PROPERTY",
            "NamedIndividual", "NAMED_INDIVIDUAL",
            "Datatype", "DATATYPE");

    private TagEntities() {}

    public record Target(String iri, String storedType, String apiType) {

        public Target {
            Objects.requireNonNull(iri, "iri");
            Objects.requireNonNull(storedType, "stored type");
            Objects.requireNonNull(apiType, "api type");
        }
    }

    public static boolean isNamedType(String entityType) {
        if (entityType == null || entityType.isBlank()) {
            return false;
        }
        return API_TO_STORED.containsKey(entityType.strip().toUpperCase(Locale.ROOT));
    }

    public static Target parse(String entityIri, String entityType) {
        return new Target(parseIri(entityIri), parseStoredType(entityType), parseApiType(entityType));
    }

    public static Target fromStored(String entityIri, String storedType) {
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(storedType, "entity type");
        String apiType = STORED_TO_API.get(storedType);
        if (apiType == null) {
            throw new IllegalArgumentException("unsupported entity type: " + storedType);
        }
        return new Target(entityIri, storedType, apiType);
    }

    private static String parseIri(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        String stripped = raw.strip();
        if (stripped.startsWith("_:")) {
            throw new IllegalArgumentException("anonymous individuals cannot be tagged");
        }
        final URI uri;
        try {
            uri = URI.create(stripped);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("entity iri must be an absolute IRI");
        }
        if (!uri.isAbsolute()) {
            throw new IllegalArgumentException("entity iri must be an absolute IRI");
        }
        return stripped;
    }

    private static String parseApiType(String raw) {
        String upper = normalizeApiType(raw);
        if (!API_TO_STORED.containsKey(upper)) {
            throw unsupportedType(raw);
        }
        return upper;
    }

    private static String parseStoredType(String raw) {
        String upper = normalizeApiType(raw);
        String stored = API_TO_STORED.get(upper);
        if (stored == null) {
            throw unsupportedType(raw);
        }
        return stored;
    }

    private static String normalizeApiType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
        String upper = raw.strip().toUpperCase(Locale.ROOT);
        if ("ANONYMOUS_INDIVIDUAL".equals(upper) || "ANONYMOUSINDIVIDUAL".equals(upper.replace("_", ""))) {
            throw new IllegalArgumentException("anonymous individuals cannot be tagged");
        }
        return upper;
    }

    private static IllegalArgumentException unsupportedType(String raw) {
        return new IllegalArgumentException(
                "entity type must be CLASS, OBJECT_PROPERTY, DATA_PROPERTY, ANNOTATION_PROPERTY,"
                        + " NAMED_INDIVIDUAL, or DATATYPE: "
                        + raw);
    }
}
