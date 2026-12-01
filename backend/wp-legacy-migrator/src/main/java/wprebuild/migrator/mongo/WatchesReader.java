package wprebuild.migrator.mongo;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads {@code Watches} documents (Morphia {@code WatchRecord}).
 *
 * <p>Mongo fields: {@code projectId}, {@code userId}, {@code entity.{type,iri}}, {@code type}.
 * Interchange flattens to {@code userId}, {@code entityIri}, {@code entityType}, {@code watchType}
 * in {@link #interchangeLine()}.
 */
public final class WatchesReader {

    public static final String FILE_NAME = "Watches.json";

    private static final String PROJECT_ID = "projectId";
    private static final String USER_ID = "userId";
    private static final String ENTITY = "entity";
    private static final String TYPE = "type";
    private static final String IRI = "iri";
    private static final String ENTITY_IRI = "entityIri";
    private static final String ENTITY_TYPE = "entityType";
    private static final String WATCH_TYPE = "watchType";

    private static final Set<String> ENTITY_TYPES =
            Set.of("Class", "ObjectProperty", "DataProperty", "AnnotationProperty", "NamedIndividual", "Datatype");
    private static final Set<String> WATCH_TYPES = Set.of("ENTITY", "BRANCH");

    private WatchesReader() {}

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
            String projectId = MongoJson.requiredText(node, PROJECT_ID);
            String userId = MongoJson.requiredText(node, USER_ID);
            EntityRef entity = readEntity(node.get(ENTITY));
            String watchType = MongoJson.requiredText(node, TYPE);
            if (!WATCH_TYPES.contains(watchType)) {
                throw new IllegalArgumentException(TYPE + " must be ENTITY or BRANCH");
            }
            return new Document(projectId, userId, entity, watchType);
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

    public record EntityRef(String type, String iri) {}

    public record Document(String projectId, String userId, EntityRef entity, String watchType) {

        String duplicateKey() {
            return userId + '\0' + entity.iri() + '\0' + entity.type();
        }

        /** One interchange JSONL object (no projectId; file lives under the project directory). */
        public Map<String, Object> interchangeLine() {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put(USER_ID, userId);
            line.put(ENTITY_IRI, entity.iri());
            line.put(ENTITY_TYPE, entity.type());
            line.put(WATCH_TYPE, watchType);
            return line;
        }
    }
}
