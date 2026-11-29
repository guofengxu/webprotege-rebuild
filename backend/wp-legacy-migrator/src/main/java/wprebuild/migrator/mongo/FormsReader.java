package wprebuild.migrator.mongo;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads {@code Forms} documents ({@code FormDescriptorRecord}: projectId, ordinal, formDescriptor).
 */
public final class FormsReader {

    public static final String FILE_NAME = "Forms.json";

    static final String PROJECT_ID = "projectId";
    static final String ORDINAL = "ordinal";
    static final String FORM_DESCRIPTOR = "formDescriptor";
    static final String FORM_ID = "formId";

    private FormsReader() {}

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
            JsonNode descriptor = node.get(FORM_DESCRIPTOR);
            if (descriptor == null || descriptor.isNull() || !descriptor.isObject()) {
                throw new IllegalArgumentException(FORM_DESCRIPTOR + " is not an object");
            }
            return new Document(
                    MongoJson.requiredText(node, PROJECT_ID),
                    MongoJson.requiredText(descriptor, FORM_ID),
                    MongoJson.intOrZero(node, ORDINAL),
                    descriptor.deepCopy());
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(FILE_NAME + "[" + index + "]: " + exception.getMessage(), exception);
        }
    }

    public record Document(String projectId, String formId, int ordinal, JsonNode formDescriptor) {

        public Document {
            formDescriptor = formDescriptor.deepCopy();
        }

        @Override
        public JsonNode formDescriptor() {
            return formDescriptor.deepCopy();
        }
    }
}
