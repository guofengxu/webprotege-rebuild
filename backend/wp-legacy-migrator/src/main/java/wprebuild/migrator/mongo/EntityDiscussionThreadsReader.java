package wprebuild.migrator.mongo;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Reads {@code EntityDiscussionThreads} documents (Morphia {@code EntityDiscussionThread}).
 *
 * <p>Mongo fields: {@code _id}, {@code projectId}, {@code entity.{type,iri}}, {@code status},
 * {@code comments[]} with comment {@code _id}. Interchange remaps ids to {@code threadId} /
 * {@code comments[].id} in {@link #interchangeLine()}.
 */
public final class EntityDiscussionThreadsReader {

    public static final String FILE_NAME = "EntityDiscussionThreads.json";

    private static final String ID = "_id";
    private static final String PROJECT_ID = "projectId";
    private static final String ENTITY = "entity";
    private static final String STATUS = "status";
    private static final String COMMENTS = "comments";
    private static final String TYPE = "type";
    private static final String IRI = "iri";
    private static final String CREATED_BY = "createdBy";
    private static final String CREATED_AT = "createdAt";
    private static final String UPDATED_AT = "updatedAt";
    private static final String BODY = "body";
    private static final String RENDERED_BODY = "renderedBody";

    private static final Set<String> ENTITY_TYPES =
            Set.of("Class", "ObjectProperty", "DataProperty", "AnnotationProperty", "NamedIndividual", "Datatype");
    private static final Set<String> STATUSES = Set.of("OPEN", "CLOSED");

    private EntityDiscussionThreadsReader() {}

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
            String threadId = MongoJson.requiredText(node, ID);
            String projectId = MongoJson.requiredText(node, PROJECT_ID);
            EntityRef entity = readEntity(node.get(ENTITY));
            String status = MongoJson.requiredText(node, STATUS);
            if (!STATUSES.contains(status)) {
                throw new IllegalArgumentException(STATUS + " must be OPEN or CLOSED");
            }
            return new Document(threadId, projectId, entity, status, readComments(node.get(COMMENTS)));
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

    private static List<Comment> readComments(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException(COMMENTS + " is not an array");
        }
        List<Comment> comments = new ArrayList<>();
        HashSet<String> ids = new HashSet<>();
        int index = 0;
        for (JsonNode item : node) {
            Comment comment = readComment(item, index);
            if (!ids.add(comment.id())) {
                throw new IllegalArgumentException(COMMENTS + "[" + index + "]: duplicate comment id " + comment.id());
            }
            comments.add(comment);
            index++;
        }
        return List.copyOf(comments);
    }

    private static Comment readComment(JsonNode node, int index) {
        try {
            if (node == null || !node.isObject()) {
                throw new IllegalArgumentException("comment is not an object");
            }
            String id = commentId(node);
            String createdBy = MongoJson.requiredText(node, CREATED_BY);
            long createdAt = MongoJson.requiredEpochMillis(node, CREATED_AT);
            Optional<Long> updatedAt = MongoJson.optionalEpochMillis(node, UPDATED_AT);
            String body = MongoJson.requiredText(node, BODY);
            String renderedBody = MongoJson.nullableText(node, RENDERED_BODY);
            return new Comment(id, createdBy, createdAt, updatedAt, body, renderedBody);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(COMMENTS + "[" + index + "]: " + exception.getMessage(), exception);
        }
    }

    private static String commentId(JsonNode node) {
        Optional<String> underscored = MongoJson.optionalText(node, ID);
        if (underscored.isPresent()) {
            return underscored.get();
        }
        return MongoJson.requiredText(node, "id");
    }

    public record EntityRef(String type, String iri) {}

    public record Comment(
            String id, String createdBy, long createdAt, Optional<Long> updatedAt, String body, String renderedBody) {}

    public record Document(String threadId, String projectId, EntityRef entity, String status, List<Comment> comments) {

        public Document {
            comments = List.copyOf(comments);
        }

        /** One interchange JSONL object (no projectId; file lives under the project directory). */
        public Map<String, Object> interchangeLine() {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("threadId", threadId);
            Map<String, Object> entityMap = new LinkedHashMap<>();
            entityMap.put(TYPE, entity.type());
            entityMap.put(IRI, entity.iri());
            line.put(ENTITY, entityMap);
            line.put(STATUS, status);
            List<Map<String, Object>> commentLines = new ArrayList<>(comments.size());
            for (Comment comment : comments) {
                Map<String, Object> commentLine = new LinkedHashMap<>();
                commentLine.put("id", comment.id());
                commentLine.put(CREATED_BY, comment.createdBy());
                commentLine.put(CREATED_AT, comment.createdAt());
                commentLine.put(UPDATED_AT, comment.updatedAt().orElse(null));
                commentLine.put(BODY, comment.body());
                commentLine.put(RENDERED_BODY, comment.renderedBody());
                commentLines.add(commentLine);
            }
            line.put(COMMENTS, commentLines);
            return line;
        }
    }
}
