package wprebuild.app.migration;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads {@code tags.jsonl} / {@code entity-tags.jsonl} for IC-12. Both absent → empty optional
 * (old package). Damaged JSON and shape errors fail the package (P6-99).
 */
final class TagsMigrationReader {

    static final String TAGS = "tags.jsonl";

    static final String ENTITY_TAGS = "entity-tags.jsonl";

    static final List<String> TAGS_FILES = List.of(TAGS, ENTITY_TAGS);

    private static final Set<String> ENTITY_TYPES =
            Set.of("Class", "ObjectProperty", "DataProperty", "AnnotationProperty", "NamedIndividual", "Datatype");

    private static final Pattern UUID_PATTERN =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private static final JsonMapper JSON = new JsonMapper();

    private TagsMigrationReader() {}

    static Optional<ImportedTags> read(Path root, Path projectDir, List<MigrationFailure> failures) {
        Path tagsFile = projectDir.resolve(TAGS);
        Path entityTagsFile = projectDir.resolve(ENTITY_TAGS);
        boolean tagsPresent = Files.isRegularFile(tagsFile) && contained(root, tagsFile);
        boolean entityTagsPresent = Files.isRegularFile(entityTagsFile) && contained(root, entityTagsFile);
        if (!tagsPresent && !entityTagsPresent) {
            return Optional.empty();
        }
        if (tagsPresent != entityTagsPresent) {
            failures.add(new MigrationFailure(
                    "IC-12",
                    location(projectDir, tagsPresent ? ENTITY_TAGS : TAGS),
                    "tags.jsonl and entity-tags.jsonl must both be present or both absent"));
            return Optional.empty();
        }
        int before = failures.size();
        List<ImportedTag> tags = readTags(projectDir, tagsFile, failures);
        Set<UUID> tagIds = new HashSet<>();
        for (ImportedTag tag : tags) {
            tagIds.add(tag.tagId());
        }
        List<ImportedEntityTags> entityTags = readEntityTags(projectDir, entityTagsFile, tagIds, failures);
        if (failures.size() != before) {
            return Optional.empty();
        }
        return Optional.of(new ImportedTags(tags, entityTags));
    }

    private static List<ImportedTag> readTags(Path projectDir, Path file, List<MigrationFailure> failures) {
        List<JsonNode> lines = readJsonlObjects(projectDir, TAGS, file, failures);
        if (lines == null) {
            return List.of();
        }
        Set<UUID> seenIds = new HashSet<>();
        Set<String> seenLabels = new HashSet<>();
        List<ImportedTag> tags = new ArrayList<>();
        for (int index = 0; index < lines.size(); index++) {
            parseTag(projectDir, lines.get(index), index + 1, seenIds, seenLabels, tags, failures);
        }
        return tags;
    }

    private static void parseTag(
            Path projectDir,
            JsonNode line,
            int lineNumber,
            Set<UUID> seenIds,
            Set<String> seenLabels,
            List<ImportedTag> tags,
            List<MigrationFailure> failures) {
        String where = location(projectDir, TAGS) + ":line " + lineNumber;
        UUID tagId = uuid(line.get("tagId"), where, "tagId must be a UUID", failures);
        if (tagId != null && !seenIds.add(tagId)) {
            failures.add(new MigrationFailure("IC-12", where, "duplicate tagId " + tagId));
            tagId = null;
        }
        String label = text(line.get("label"));
        if (label == null) {
            failures.add(new MigrationFailure("IC-12", where, "label must be a non-blank string"));
        } else if (!seenLabels.add(label)) {
            failures.add(new MigrationFailure("IC-12", where, "duplicate label " + label));
            label = null;
        }
        String description = stringField(line.get("description"), where, "description must be a string", failures);
        String color = text(line.get("color"));
        if (color == null) {
            failures.add(new MigrationFailure("IC-12", where, "color must be a non-blank string"));
        }
        String backgroundColor = text(line.get("backgroundColor"));
        if (backgroundColor == null) {
            failures.add(new MigrationFailure("IC-12", where, "backgroundColor must be a non-blank string"));
        }
        JsonNode criteria = line.get("criteria");
        String criteriaJson = null;
        if (criteria == null || !criteria.isArray()) {
            failures.add(new MigrationFailure("IC-12", where, "criteria must be an array"));
        } else {
            criteriaJson = criteria.toString();
        }
        if (tagId != null
                && label != null
                && description != null
                && color != null
                && backgroundColor != null
                && criteriaJson != null) {
            tags.add(new ImportedTag(tagId, label, description, color, backgroundColor, criteriaJson));
        }
    }

    private static List<ImportedEntityTags> readEntityTags(
            Path projectDir, Path file, Set<UUID> tagIds, List<MigrationFailure> failures) {
        List<JsonNode> lines = readJsonlObjects(projectDir, ENTITY_TAGS, file, failures);
        if (lines == null) {
            return List.of();
        }
        Set<String> seen = new HashSet<>();
        List<ImportedEntityTags> entityTags = new ArrayList<>();
        for (int index = 0; index < lines.size(); index++) {
            parseEntityTags(projectDir, lines.get(index), index + 1, tagIds, seen, entityTags, failures);
        }
        return entityTags;
    }

    private static void parseEntityTags(
            Path projectDir,
            JsonNode line,
            int lineNumber,
            Set<UUID> catalogue,
            Set<String> seen,
            List<ImportedEntityTags> entityTags,
            List<MigrationFailure> failures) {
        String where = location(projectDir, ENTITY_TAGS) + ":line " + lineNumber;
        String entityIri = text(line.get("entityIri"));
        if (entityIri == null) {
            failures.add(new MigrationFailure("IC-12", where, "entityIri must be a non-blank string"));
        }
        String entityType = text(line.get("entityType"));
        if (entityType == null || !ENTITY_TYPES.contains(entityType)) {
            failures.add(new MigrationFailure("IC-12", where, "entityType must be an OWL EntityType.getName() value"));
            entityType = null;
        }
        JsonNode tagIdNode = line.get("tagIds");
        List<UUID> ids = null;
        if (tagIdNode == null || !tagIdNode.isArray()) {
            failures.add(new MigrationFailure("IC-12", where, "tagIds must be an array"));
        } else {
            ids = parseTagIds(where, tagIdNode, catalogue, failures);
        }
        if (entityIri != null && entityType != null) {
            String key = entityIri + '\0' + entityType;
            if (!seen.add(key)) {
                failures.add(new MigrationFailure(
                        "IC-12", where, "duplicate entity tags for " + entityType + " " + entityIri));
                return;
            }
        }
        if (entityIri != null && entityType != null && ids != null) {
            entityTags.add(new ImportedEntityTags(entityIri, entityType, ids));
        }
    }

    private static List<UUID> parseTagIds(
            String where, JsonNode tagIdNode, Set<UUID> catalogue, List<MigrationFailure> failures) {
        List<UUID> ids = new ArrayList<>();
        Set<UUID> lineIds = new HashSet<>();
        boolean ok = true;
        for (int index = 0; index < tagIdNode.size(); index++) {
            UUID tagId = uuid(tagIdNode.get(index), where, "tagIds[" + index + "] must be a UUID", failures);
            if (tagId == null) {
                ok = false;
                continue;
            }
            if (!lineIds.add(tagId)) {
                failures.add(new MigrationFailure("IC-12", where, "tagIds[" + index + "] duplicates " + tagId));
                ok = false;
                continue;
            }
            if (!catalogue.contains(tagId)) {
                failures.add(new MigrationFailure(
                        "IC-12", where, "tagIds[" + index + "] " + tagId + " is not listed in tags.jsonl"));
                ok = false;
                continue;
            }
            ids.add(tagId);
        }
        return ok ? List.copyOf(ids) : null;
    }

    private static List<JsonNode> readJsonlObjects(
            Path projectDir, String name, Path file, List<MigrationFailure> failures) {
        String location = location(projectDir, name);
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
                                new MigrationFailure("IC-12", location + ":line " + lineNumber, "not a JSON object"));
                        readable = false;
                        continue;
                    }
                    objects.add(node);
                } catch (JacksonException ex) {
                    failures.add(new MigrationFailure("IC-12", location + ":line " + lineNumber, "not a JSON object"));
                    readable = false;
                }
            }
        } catch (IOException ex) {
            failures.add(new MigrationFailure("IC-12", location, "cannot read file"));
            return null;
        }
        return readable ? objects : null;
    }

    private static UUID uuid(JsonNode node, String where, String detail, List<MigrationFailure> failures) {
        String value = text(node);
        if (value == null || !UUID_PATTERN.matcher(value).matches()) {
            failures.add(new MigrationFailure("IC-12", where, detail));
            return null;
        }
        return UUID.fromString(value);
    }

    private static String stringField(JsonNode node, String where, String detail, List<MigrationFailure> failures) {
        if (node == null || node.isNull() || node.isMissingNode() || !node.isString()) {
            failures.add(new MigrationFailure("IC-12", where, detail));
            return null;
        }
        return node.asString();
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

    private static String location(Path projectDir, String name) {
        return "projects/" + projectDir.getFileName() + "/" + name;
    }
}
