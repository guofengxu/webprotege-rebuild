package wprebuild.migrator.mongo;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads {@code FormSelectors} documents ({@code EntityFormSelector}: projectId, formId, criteria).
 */
public final class FormSelectorsReader {

    public static final String FILE_NAME = "FormSelectors.json";

    static final String PROJECT_ID = "projectId";
    static final String FORM_ID = "formId";
    static final String CRITERIA = "criteria";

    private FormSelectorsReader() {}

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
            JsonNode criteria = node.get(CRITERIA);
            if (criteria == null || criteria.isNull() || !criteria.isObject()) {
                throw new IllegalArgumentException(CRITERIA + " is not an object");
            }
            return new Document(
                    MongoJson.requiredText(node, PROJECT_ID),
                    MongoJson.requiredText(node, FORM_ID),
                    criteria.deepCopy());
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(FILE_NAME + "[" + index + "]: " + exception.getMessage(), exception);
        }
    }

    public record Document(String projectId, String formId, JsonNode criteria) {

        public Document {
            criteria = criteria.deepCopy();
        }

        @Override
        public JsonNode criteria() {
            return criteria.deepCopy();
        }
    }
}
