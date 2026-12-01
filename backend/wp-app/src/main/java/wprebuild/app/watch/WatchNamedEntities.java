package wprebuild.app.watch;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLEntity;

/**
 * Named OWL entities accepted by the watch API (BS-21). Anonymous individuals are rejected.
 *
 * <p>GateGuard facts: called by GetEntityWatch, SetEntityWatch, WatchViews, WatchController;
 * Glob found none; no data files; user asked {@code 完成下一个任务卡}.
 */
public final class WatchNamedEntities {

    private static final Map<String, EntityType<?>> API_TYPES = Map.of(
            "CLASS", EntityType.CLASS,
            "OBJECT_PROPERTY", EntityType.OBJECT_PROPERTY,
            "DATA_PROPERTY", EntityType.DATA_PROPERTY,
            "ANNOTATION_PROPERTY", EntityType.ANNOTATION_PROPERTY,
            "NAMED_INDIVIDUAL", EntityType.NAMED_INDIVIDUAL,
            "DATATYPE", EntityType.DATATYPE);

    private static final Map<String, String> STORED_TO_API = Map.of(
            EntityType.CLASS.getName(), "CLASS",
            EntityType.OBJECT_PROPERTY.getName(), "OBJECT_PROPERTY",
            EntityType.DATA_PROPERTY.getName(), "DATA_PROPERTY",
            EntityType.ANNOTATION_PROPERTY.getName(), "ANNOTATION_PROPERTY",
            EntityType.NAMED_INDIVIDUAL.getName(), "NAMED_INDIVIDUAL",
            EntityType.DATATYPE.getName(), "DATATYPE");

    private WatchNamedEntities() {}

    public record Target(IRI iri, EntityType<?> type) {

        public Target {
            Objects.requireNonNull(iri, "iri");
            Objects.requireNonNull(type, "type");
        }

        public String storedType() {
            return type.getName();
        }

        public String apiType() {
            return WatchNamedEntities.apiType(type);
        }

        public OWLEntity toEntity(OWLDataFactory data) {
            Objects.requireNonNull(data, "data factory");
            return data.getOWLEntity(asEntityType(type), iri);
        }
    }

    public static Target parse(String entityIri, String entityType) {
        return new Target(parseIri(entityIri), parseApiType(entityType));
    }

    public static Target fromStored(String entityIri, String storedType) {
        Objects.requireNonNull(entityIri, "entity iri");
        Objects.requireNonNull(storedType, "entity type");
        String apiType = STORED_TO_API.get(storedType);
        if (apiType == null) {
            throw new IllegalArgumentException("unsupported entity type: " + storedType);
        }
        return new Target(IRI.create(entityIri), API_TYPES.get(apiType));
    }

    public static String apiType(EntityType<?> type) {
        Objects.requireNonNull(type, "type");
        String apiType = STORED_TO_API.get(type.getName());
        if (apiType == null) {
            throw new IllegalArgumentException("unsupported entity type: " + type.getName());
        }
        return apiType;
    }

    public static WatchType parseWatchType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip().toUpperCase(Locale.ROOT);
        try {
            return WatchType.valueOf(value);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("watch type must be ENTITY or BRANCH");
        }
    }

    private static IRI parseIri(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("entity iri must not be blank");
        }
        String stripped = raw.strip();
        if (stripped.startsWith("_:")) {
            throw new IllegalArgumentException("anonymous individuals cannot be watched");
        }
        IRI iri = IRI.create(stripped);
        if (!iri.isAbsolute()) {
            throw new IllegalArgumentException("entity iri must be an absolute IRI");
        }
        return iri;
    }

    private static EntityType<?> parseApiType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("entity type must not be blank");
        }
        String stripped = raw.strip();
        String upper = stripped.toUpperCase(Locale.ROOT);
        if ("ANONYMOUS_INDIVIDUAL".equals(upper) || "ANONYMOUSINDIVIDUAL".equals(upper.replace("_", ""))) {
            throw new IllegalArgumentException("anonymous individuals cannot be watched");
        }
        EntityType<?> type = API_TYPES.get(upper);
        if (type == null) {
            throw new IllegalArgumentException(
                    "entity type must be CLASS, OBJECT_PROPERTY, DATA_PROPERTY, ANNOTATION_PROPERTY,"
                            + " NAMED_INDIVIDUAL, or DATATYPE");
        }
        return type;
    }

    @SuppressWarnings("unchecked")
    private static EntityType<OWLEntity> asEntityType(EntityType<?> type) {
        return (EntityType<OWLEntity>) type;
    }
}
