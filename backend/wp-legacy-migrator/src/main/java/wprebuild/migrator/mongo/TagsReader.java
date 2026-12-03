package wprebuild.migrator.mongo;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads {@code Tags} documents (Jackson {@code Tag}: {@code _id}, projectId, label, colours,
 * criteria).
 *
 * <p>{@code criteria} is copied as the original JSON array so the {@code match} type discriminator
 * is preserved (BS-23: do not round-trip through a RootCriteria registry).
 */
public final class TagsReader {

    public static final String FILE_NAME = "Tags.json";

    private static final String ID = "_id";
    private static final String PROJECT_ID = "projectId";
    private static final String LABEL = "label";
    private static final String DESCRIPTION = "description";
    private static final String COLOR = "color";
    private static final String BACKGROUND_COLOR = "backgroundColor";
    private static final String CRITERIA = "criteria";
    private static final String TAG_ID = "tagId";

    private TagsReader() {}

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
                    MongoJson.requiredText(node, ID),
                    MongoJson.requiredText(node, PROJECT_ID),
                    MongoJson.requiredText(node, LABEL),
                    MongoJson.text(node, DESCRIPTION),
                    MongoJson.requiredText(node, COLOR),
                    MongoJson.requiredText(node, BACKGROUND_COLOR),
                    MongoJson.arrayOrEmpty(node, CRITERIA));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(FILE_NAME + "[" + index + "]: " + exception.getMessage(), exception);
        }
    }

    public record Document(
            String tagId,
            String projectId,
            String label,
            String description,
            String color,
            String backgroundColor,
            JsonNode criteria) {

        public Document {
            criteria = criteria.deepCopy();
        }

        @Override
        public JsonNode criteria() {
            return criteria.deepCopy();
        }

        /** One interchange JSONL object (no projectId; file lives under the project directory). */
        public Map<String, Object> interchangeLine() {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put(TAG_ID, tagId);
            line.put(LABEL, label);
            line.put(DESCRIPTION, description);
            line.put(COLOR, color);
            line.put(BACKGROUND_COLOR, backgroundColor);
            line.put(CRITERIA, criteria());
            return line;
        }
    }
}
