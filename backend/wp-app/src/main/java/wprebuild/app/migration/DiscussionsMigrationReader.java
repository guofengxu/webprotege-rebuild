package wprebuild.app.migration;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.discussion.DiscussionStatus;

/**
 * Reads {@code discussion-threads.jsonl} for IC-10. Absent → empty optional (old package). Package
 * {@code renderedBody} is shape-checked only; the importer re-renders from {@code body}.
 */
final class DiscussionsMigrationReader {

    static final String DISCUSSION_THREADS = "discussion-threads.jsonl";

    private static final Set<String> ENTITY_TYPES =
            Set.of("Class", "ObjectProperty", "DataProperty", "AnnotationProperty", "NamedIndividual", "Datatype");

    private static final Pattern UUID_PATTERN =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private static final JsonMapper JSON = new JsonMapper();

    private DiscussionsMigrationReader() {}

    static Optional<List<ImportedDiscussionThread>> read(Path root, Path projectDir, List<MigrationFailure> failures) {
        Path file = projectDir.resolve(DISCUSSION_THREADS);
        if (!Files.isRegularFile(file) || !contained(root, file)) {
            // Pre-P6-80 packages omit the file; treat as no discussions.
            return Optional.empty();
        }
        int before = failures.size();
        List<JsonNode> lines = readJsonlObjects(projectDir, file, failures);
        if (lines == null) {
            return Optional.empty();
        }
        Set<UUID> threadIds = new HashSet<>();
        Set<UUID> commentIds = new HashSet<>();
        List<ImportedDiscussionThread> threads = new ArrayList<>();
        for (int index = 0; index < lines.size(); index++) {
            parseThread(projectDir, lines.get(index), index + 1, threadIds, commentIds, threads, failures);
        }
        if (failures.size() != before) {
            return Optional.empty();
        }
        threads = threads.stream()
                .sorted(Comparator.comparing(ImportedDiscussionThread::threadId))
                .toList();
        return Optional.of(threads);
    }

    private static void parseThread(
            Path projectDir,
            JsonNode line,
            int lineNumber,
            Set<UUID> threadIds,
            Set<UUID> commentIds,
            List<ImportedDiscussionThread> threads,
            List<MigrationFailure> failures) {
        String where = location(projectDir) + ":line " + lineNumber;
        UUID threadId = uuid(line.get("threadId"), where, "threadId", failures);
        if (threadId == null) {
            return;
        }
        if (!threadIds.add(threadId)) {
            failures.add(new MigrationFailure("IC-10", where, "duplicate threadId " + threadId));
            return;
        }
        String entityType = null;
        String entityIri = null;
        JsonNode entity = line.get("entity");
        if (entity == null || !entity.isObject()) {
            failures.add(new MigrationFailure("IC-10", where, "entity must be an object"));
        } else {
            entityType = text(entity.get("type"));
            if (entityType == null || !ENTITY_TYPES.contains(entityType)) {
                failures.add(
                        new MigrationFailure("IC-10", where, "entity.type must be an OWL EntityType.getName() value"));
                entityType = null;
            }
            entityIri = text(entity.get("iri"));
            if (entityIri == null) {
                failures.add(new MigrationFailure("IC-10", where, "entity.iri must be a non-blank string"));
            }
        }
        DiscussionStatus status = null;
        String statusText = text(line.get("status"));
        if (statusText == null || (!statusText.equals("OPEN") && !statusText.equals("CLOSED"))) {
            failures.add(new MigrationFailure("IC-10", where, "status must be OPEN or CLOSED"));
        } else {
            status = DiscussionStatus.valueOf(statusText);
        }
        JsonNode commentsNode = line.get("comments");
        if (commentsNode == null || !commentsNode.isArray()) {
            failures.add(new MigrationFailure("IC-10", where, "comments must be an array"));
            return;
        }
        List<ImportedDiscussionComment> comments = new ArrayList<>();
        boolean commentsOk = true;
        for (int index = 0; index < commentsNode.size(); index++) {
            ImportedDiscussionComment comment =
                    parseComment(where, commentsNode.get(index), index, commentIds, failures);
            if (comment == null) {
                commentsOk = false;
            } else {
                comments.add(comment);
            }
        }
        if (entityType != null && entityIri != null && status != null && commentsOk) {
            threads.add(new ImportedDiscussionThread(threadId, entityIri, entityType, status, comments));
        }
    }

    private static ImportedDiscussionComment parseComment(
            String threadWhere, JsonNode comment, int index, Set<UUID> commentIds, List<MigrationFailure> failures) {
        String where = threadWhere + " comment " + index;
        if (comment == null || !comment.isObject()) {
            failures.add(new MigrationFailure("IC-10", where, "comment must be an object"));
            return null;
        }
        UUID id = uuid(comment.get("id"), where, "id", failures);
        if (id != null && !commentIds.add(id)) {
            failures.add(new MigrationFailure("IC-10", where, "duplicate comment id " + id));
            id = null;
        }
        String createdBy = text(comment.get("createdBy"));
        if (createdBy == null) {
            failures.add(new MigrationFailure("IC-10", where, "createdBy must be a non-blank string"));
        }
        Long createdAt = integral(comment.get("createdAt"));
        if (createdAt == null) {
            failures.add(new MigrationFailure("IC-10", where, "createdAt must be an integer epoch millis"));
        }
        JsonNode updatedNode = comment.get("updatedAt");
        Instant updatedAt = null;
        boolean updatedOk = true;
        if (updatedNode != null && !updatedNode.isNull()) {
            Long updated = integral(updatedNode);
            if (updated == null) {
                failures.add(new MigrationFailure("IC-10", where, "updatedAt must be null or an integer epoch millis"));
                updatedOk = false;
            } else {
                updatedAt = Instant.ofEpochMilli(updated);
            }
        }
        String body = text(comment.get("body"));
        if (body == null) {
            failures.add(new MigrationFailure("IC-10", where, "body must be a non-blank string"));
        }
        // IC-10: renderedBody must be present (string or null); value is ignored at import.
        boolean renderedOk = true;
        if (!comment.has("renderedBody")) {
            failures.add(new MigrationFailure("IC-10", where, "renderedBody must be present (string or null)"));
            renderedOk = false;
        } else {
            JsonNode renderedBody = comment.get("renderedBody");
            if (!renderedBody.isNull() && !renderedBody.isString()) {
                failures.add(new MigrationFailure("IC-10", where, "renderedBody must be a string or null"));
                renderedOk = false;
            }
        }
        if (id == null || createdBy == null || createdAt == null || body == null || !updatedOk || !renderedOk) {
            return null;
        }
        return new ImportedDiscussionComment(
                id, createdBy, Instant.ofEpochMilli(createdAt), Optional.ofNullable(updatedAt), body, index);
    }

    private static List<JsonNode> readJsonlObjects(Path projectDir, Path file, List<MigrationFailure> failures) {
        String location = location(projectDir);
        List<JsonNode> objects = new ArrayList<>();
        boolean readable = true;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isEmpty()) {
                    continue;
                }
                try {
                    JsonNode node = JSON.readTree(line);
                    if (!node.isObject()) {
                        failures.add(
                                new MigrationFailure("IC-10", location + ":line " + lineNumber, "not a JSON object"));
                        readable = false;
                        continue;
                    }
                    objects.add(node);
                } catch (JacksonException ex) {
                    failures.add(new MigrationFailure("IC-10", location + ":line " + lineNumber, "not a JSON object"));
                    readable = false;
                }
            }
        } catch (IOException ex) {
            failures.add(new MigrationFailure("IC-10", location, "cannot read file"));
            return null;
        }
        return readable ? objects : null;
    }

    private static UUID uuid(JsonNode node, String where, String field, List<MigrationFailure> failures) {
        String value = text(node);
        if (value == null || !UUID_PATTERN.matcher(value).matches()) {
            failures.add(new MigrationFailure("IC-10", where, field + " must be a UUID"));
            return null;
        }
        return UUID.fromString(value);
    }

    private static Long integral(JsonNode node) {
        if (node == null
                || node.isNull()
                || node.isMissingNode()
                || !node.isIntegralNumber()
                || !node.canConvertToLong()) {
            return null;
        }
        return node.longValue();
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode() || !node.isString()) {
            return null;
        }
        String value = node.asString();
        return value.isBlank() ? null : value;
    }

    private static boolean contained(Path root, Path file) {
        try {
            return file.toRealPath().startsWith(root.toRealPath());
        } catch (IOException ex) {
            return false;
        }
    }

    private static String location(Path projectDir) {
        return "projects/" + projectDir.getFileName() + "/" + DISCUSSION_THREADS;
    }
}
