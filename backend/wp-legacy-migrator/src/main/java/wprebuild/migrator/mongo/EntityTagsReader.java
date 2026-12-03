package wprebuild.migrator.mongo;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads {@code EntityTags} documents (Morphia {@code EntityTags}: projectId, entity, tags[]).
 *
 * <p>Interchange flattens to {@code entityIri}, {@code entityType}, {@code tagIds} in {@link
 * #interchangeLine()}.
 */
public final class EntityTagsReader {

    public static final String FILE_NAME = "EntityTags.json";

    private static final String PROJECT_ID = "projectId";
    private static final String ENTITY = "entity";
    private static final String TAGS = "tags";
    private static final String TYPE = "type";
    private static final String IRI = "iri";
    private static final String ENTITY_IRI = "entityIri";
    private static final String ENTITY_TYPE = "entityType";
    private static final String TAG_IDS = "tagIds";

    private static final Set<String> ENTITY_TYPES =
            Set.of("Class", "ObjectProperty", "DataProperty", "AnnotationProperty", "NamedIndividual", "Datatype");

    private EntityTagsReader() {}

    public static List<Document> read(Path file) {
        List<JsonNode> nodes = MongoJson.array(file);
        List<Document> documents = new ArrayList<>();
        for (int index = 0; index < nodes.size(); index++) {
            documents.add(readOne(nodes.get(index), index));
        }
        return List.copyOf(documents);
    }

    private static Document readOne(JsonNode node, int index) {
        try {
            if (!node.isObject()) {
                throw new IllegalArgumentException("document is not an object");
            }
            return new Document(
                    MongoJson.requiredText(node, PROJECT_ID),
                    readEntity(node.get(ENTITY)),
                    requireTagIds(MongoJson.strings(node, TAGS)));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(FILE_NAME + "[" + index + "]: " + exception.getMessage(), exception);
        }
    }

    private static EntityRef readEntity(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            throw new IllegalArgumentException(ENTITY + " is not an object");
        }
        String type = MongoJson.requiredText(node, TYPE);
        if (!ENTITY_TYPES.contains(type)) {
            throw new IllegalArgumentException(ENTITY + "." + TYPE + " is not a recognised OWL entity type: " + type);
        }
        return new EntityRef(type, MongoJson.requiredText(node, IRI));
    }

    private static List<String> requireTagIds(List<String> tagIds) {
        for (int index = 0; index < tagIds.size(); index++) {
            if (tagIds.get(index).isBlank()) {
                throw new IllegalArgumentException(TAGS + "[" + index + "] is blank");
            }
        }
        return tagIds;
    }

    public record EntityRef(String type, String iri) {}

    public record Document(String projectId, EntityRef entity, List<String> tagIds) {

        public Document {
            tagIds = List.copyOf(tagIds);
        }

        String duplicateKey() {
            return entity.iri() + '\0' + entity.type();
        }

        /** One interchange JSONL object (no projectId; file lives under the project directory). */
        public Map<String, Object> interchangeLine() {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put(ENTITY_IRI, entity.iri());
            line.put(ENTITY_TYPE, entity.type());
            line.put(TAG_IDS, tagIds);
            return line;
        }
    }
}
