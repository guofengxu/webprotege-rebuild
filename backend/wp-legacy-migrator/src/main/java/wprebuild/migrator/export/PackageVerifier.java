package wprebuild.migrator.export;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.semanticweb.owlapi.model.IRI;

/**
 * Checks IC-1 through IC-6, IC-9 (forms), IC-10 (discussion threads), IC-11 (watches), and IC-12
 * (tags) for every project in a migration package.
 */
public final class PackageVerifier {

    private static final Set<String> OWL_ENTITY_TYPES =
            Set.of("Class", "ObjectProperty", "DataProperty", "AnnotationProperty", "NamedIndividual", "Datatype");
    private static final Set<String> DISCUSSION_STATUSES = Set.of("OPEN", "CLOSED");
    private static final Set<String> WATCH_TYPES = Set.of("ENTITY", "BRANCH");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern UUID =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    public List<Failure> check(Path packageDirectory) {
        Objects.requireNonNull(packageDirectory, "packageDirectory");
        Path projects = packageDirectory.resolve("projects");
        if (!Files.isDirectory(projects)) {
            return List.of(new Failure("package", packageDirectory.toString(), "projects directory is missing"));
        }
        List<Path> projectDirs;
        try {
            projectDirs = projectDirectories(projects);
        } catch (UncheckedIOException exception) {
            return List.of(new Failure("package", projects.toString(), ioDetail(exception)));
        }
        List<Failure> failures = new ArrayList<>();
        for (Path projectDir : projectDirs) {
            try {
                checkProject(failures, projectDir);
            } catch (UncheckedIOException exception) {
                failures.add(new Failure("package", "projects/" + projectDir.getFileName(), ioDetail(exception)));
            }
        }
        return List.copyOf(failures);
    }

    private static List<Path> projectDirectories(Path projects) {
        try (Stream<Path> children = Files.list(projects)) {
            return children.filter(Files::isDirectory)
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        } catch (IOException exception) {
            throw new UncheckedIOException("cannot list " + projects, exception);
        }
    }

    private void checkProject(List<Failure> failures, Path projectDir) {
        checkChecksums(failures, projectDir);
        JsonNode manifest = readManifest(failures, projectDir);
        if (manifest == null) {
            return;
        }
        checkFormat(failures, projectDir, manifest);
        List<JsonNode> revisions = readRevisions(failures, projectDir);
        if (revisions == null) {
            return;
        }
        checkRevisionNumbers(failures, projectDir, manifest, revisions);
        checkChangeCount(failures, projectDir, manifest, revisions);
        checkChangeLines(failures, projectDir, manifest, revisions);
        checkForms(failures, projectDir);
        checkDiscussions(failures, projectDir);
        checkWatches(failures, projectDir);
        checkTags(failures, projectDir);
    }

    private static void checkDiscussions(List<Failure> failures, Path projectDir) {
        Path file = projectDir.resolve(PackageFiles.DISCUSSION_THREADS);
        if (!Files.isRegularFile(file)) {
            // Pre-P6-80 packages omit the file; P6-81 imports treat that as no discussions.
            return;
        }
        List<JsonNode> threads = readJsonlObjects(failures, projectDir, PackageFiles.DISCUSSION_THREADS, "IC-10");
        if (threads == null) {
            return;
        }
        Set<String> threadIds = new HashSet<>();
        for (int index = 0; index < threads.size(); index++) {
            checkDiscussionLine(failures, projectDir, threadIds, threads.get(index), index + 1);
        }
    }

    private static void checkDiscussionLine(
            List<Failure> failures, Path projectDir, Set<String> threadIds, JsonNode line, int lineNumber) {
        String where = location(projectDir, PackageFiles.DISCUSSION_THREADS) + ":line " + lineNumber;
        String threadId = text(line.get("threadId"));
        if (threadId == null || !UUID.matcher(threadId).matches()) {
            failures.add(new Failure("IC-10", where, "threadId must be a UUID"));
            return;
        }
        if (!threadIds.add(threadId)) {
            failures.add(new Failure("IC-10", where, "duplicate threadId " + threadId));
        }
        JsonNode entity = line.get("entity");
        if (entity == null || !entity.isObject()) {
            failures.add(new Failure("IC-10", where, "entity must be an object"));
        } else {
            String type = text(entity.get("type"));
            if (type == null || !OWL_ENTITY_TYPES.contains(type)) {
                failures.add(new Failure("IC-10", where, "entity.type must be an OWL EntityType.getName() value"));
            }
            if (text(entity.get("iri")) == null) {
                failures.add(new Failure("IC-10", where, "entity.iri must be a non-blank string"));
            }
        }
        String status = text(line.get("status"));
        if (status == null || !DISCUSSION_STATUSES.contains(status)) {
            failures.add(new Failure("IC-10", where, "status must be OPEN or CLOSED"));
        }
        JsonNode comments = line.get("comments");
        if (comments == null || !comments.isArray()) {
            failures.add(new Failure("IC-10", where, "comments must be an array"));
            return;
        }
        Set<String> commentIds = new HashSet<>();
        for (int index = 0; index < comments.size(); index++) {
            checkDiscussionComment(failures, where, commentIds, comments.get(index), index);
        }
    }

    private static void checkWatches(List<Failure> failures, Path projectDir) {
        Path file = projectDir.resolve(PackageFiles.WATCHES);
        if (!Files.isRegularFile(file)) {
            // Pre-P6-90 packages omit the file; P6-91 imports treat that as no watches.
            return;
        }
        List<JsonNode> watches = readJsonlObjects(failures, projectDir, PackageFiles.WATCHES, "IC-11");
        if (watches == null) {
            return;
        }
        Set<String> keys = new HashSet<>();
        for (int index = 0; index < watches.size(); index++) {
            checkWatchLine(failures, projectDir, keys, watches.get(index), index + 1);
        }
    }

    private static void checkWatchLine(
            List<Failure> failures, Path projectDir, Set<String> keys, JsonNode line, int lineNumber) {
        String where = location(projectDir, PackageFiles.WATCHES) + ":line " + lineNumber;
        String userId = text(line.get("userId"));
        if (userId == null) {
            failures.add(new Failure("IC-11", where, "userId must be a non-blank string"));
        }
        String entityIri = text(line.get("entityIri"));
        if (entityIri == null) {
            failures.add(new Failure("IC-11", where, "entityIri must be a non-blank string"));
        }
        String entityType = text(line.get("entityType"));
        if (entityType == null || !OWL_ENTITY_TYPES.contains(entityType)) {
            failures.add(new Failure("IC-11", where, "entityType must be an OWL EntityType.getName() value"));
        }
        String watchType = text(line.get("watchType"));
        if (watchType == null || !WATCH_TYPES.contains(watchType)) {
            failures.add(new Failure("IC-11", where, "watchType must be ENTITY or BRANCH"));
        }
        if (userId != null && entityIri != null && entityType != null) {
            String key = userId + '\0' + entityIri + '\0' + entityType;
            if (!keys.add(key)) {
                failures.add(new Failure(
                        "IC-11",
                        where,
                        "duplicate watch for user " + userId + " entity " + entityType + " " + entityIri));
            }
        }
    }

    private static void checkTags(List<Failure> failures, Path projectDir) {
        Path tagsFile = projectDir.resolve(PackageFiles.TAGS);
        Path entityTagsFile = projectDir.resolve(PackageFiles.ENTITY_TAGS);
        boolean tagsPresent = Files.isRegularFile(tagsFile);
        boolean entityTagsPresent = Files.isRegularFile(entityTagsFile);
        if (!tagsPresent && !entityTagsPresent) {
            // Pre-P6-98 packages omit both files; P6-99 imports treat that as no tags.
            return;
        }
        if (tagsPresent != entityTagsPresent) {
            failures.add(new Failure(
                    "IC-12",
                    location(projectDir, tagsPresent ? PackageFiles.ENTITY_TAGS : PackageFiles.TAGS),
                    "tags.jsonl and entity-tags.jsonl must both be present or both absent"));
            return;
        }
        Set<String> tagIds = new HashSet<>();
        Set<String> labels = new HashSet<>();
        List<JsonNode> tags = readJsonlObjects(failures, projectDir, PackageFiles.TAGS, "IC-12");
        if (tags == null) {
            return;
        }
        for (int index = 0; index < tags.size(); index++) {
            checkTagLine(failures, projectDir, tagIds, labels, tags.get(index), index + 1);
        }
        List<JsonNode> entityTags = readJsonlObjects(failures, projectDir, PackageFiles.ENTITY_TAGS, "IC-12");
        if (entityTags == null) {
            return;
        }
        Set<String> entityKeys = new HashSet<>();
        for (int index = 0; index < entityTags.size(); index++) {
            checkEntityTagLine(failures, projectDir, tagIds, entityKeys, entityTags.get(index), index + 1);
        }
    }

    private static void checkTagLine(
            List<Failure> failures,
            Path projectDir,
            Set<String> tagIds,
            Set<String> labels,
            JsonNode line,
            int lineNumber) {
        String where = location(projectDir, PackageFiles.TAGS) + ":line " + lineNumber;
        String tagId = text(line.get("tagId"));
        if (tagId == null || !UUID.matcher(tagId).matches()) {
            failures.add(new Failure("IC-12", where, "tagId must be a UUID"));
            return;
        }
        if (!tagIds.add(tagId)) {
            failures.add(new Failure("IC-12", where, "duplicate tagId " + tagId));
        }
        String label = text(line.get("label"));
        if (label == null) {
            failures.add(new Failure("IC-12", where, "label must be a non-blank string"));
        } else if (!labels.add(label)) {
            failures.add(new Failure("IC-12", where, "duplicate label " + label));
        }
        JsonNode description = line.get("description");
        if (description == null || description.isNull() || !description.isTextual()) {
            failures.add(new Failure("IC-12", where, "description must be a string"));
        }
        if (text(line.get("color")) == null) {
            failures.add(new Failure("IC-12", where, "color must be a non-blank string"));
        }
        if (text(line.get("backgroundColor")) == null) {
            failures.add(new Failure("IC-12", where, "backgroundColor must be a non-blank string"));
        }
        JsonNode criteria = line.get("criteria");
        if (criteria == null || !criteria.isArray()) {
            failures.add(new Failure("IC-12", where, "criteria must be an array"));
        }
    }

    private static void checkEntityTagLine(
            List<Failure> failures,
            Path projectDir,
            Set<String> tagIds,
            Set<String> entityKeys,
            JsonNode line,
            int lineNumber) {
        String where = location(projectDir, PackageFiles.ENTITY_TAGS) + ":line " + lineNumber;
        String entityIri = text(line.get("entityIri"));
        if (entityIri == null) {
            failures.add(new Failure("IC-12", where, "entityIri must be a non-blank string"));
        }
        String entityType = text(line.get("entityType"));
        if (entityType == null || !OWL_ENTITY_TYPES.contains(entityType)) {
            failures.add(new Failure("IC-12", where, "entityType must be an OWL EntityType.getName() value"));
        }
        JsonNode tagIdNode = line.get("tagIds");
        if (tagIdNode == null || !tagIdNode.isArray()) {
            failures.add(new Failure("IC-12", where, "tagIds must be an array"));
        } else {
            Set<String> lineIds = new HashSet<>();
            for (int index = 0; index < tagIdNode.size(); index++) {
                String tagId = text(tagIdNode.get(index));
                if (tagId == null || !UUID.matcher(tagId).matches()) {
                    failures.add(new Failure("IC-12", where, "tagIds[" + index + "] must be a UUID"));
                    continue;
                }
                if (!lineIds.add(tagId)) {
                    failures.add(new Failure("IC-12", where, "tagIds[" + index + "] duplicates " + tagId));
                    continue;
                }
                if (!tagIds.contains(tagId)) {
                    failures.add(new Failure(
                            "IC-12", where, "tagIds[" + index + "] " + tagId + " is not listed in tags.jsonl"));
                }
            }
        }
        if (entityIri != null && entityType != null) {
            String key = entityIri + '\0' + entityType;
            if (!entityKeys.add(key)) {
                failures.add(new Failure("IC-12", where, "duplicate entity tags for " + entityType + " " + entityIri));
            }
        }
    }

    private static void checkDiscussionComment(
            List<Failure> failures, String threadWhere, Set<String> commentIds, JsonNode comment, int index) {
        String where = threadWhere + " comment " + index;
        if (comment == null || !comment.isObject()) {
            failures.add(new Failure("IC-10", where, "comment must be an object"));
            return;
        }
        String id = text(comment.get("id"));
        if (id == null || !UUID.matcher(id).matches()) {
            failures.add(new Failure("IC-10", where, "id must be a UUID"));
        } else if (!commentIds.add(id)) {
            failures.add(new Failure("IC-10", where, "duplicate comment id " + id));
        }
        if (text(comment.get("createdBy")) == null) {
            failures.add(new Failure("IC-10", where, "createdBy must be a non-blank string"));
        }
        if (integral(comment.get("createdAt")) == null) {
            failures.add(new Failure("IC-10", where, "createdAt must be an integer epoch millis"));
        }
        JsonNode updatedAt = comment.get("updatedAt");
        if (updatedAt != null && !updatedAt.isNull() && integral(updatedAt) == null) {
            failures.add(new Failure("IC-10", where, "updatedAt must be null or an integer epoch millis"));
        }
        if (text(comment.get("body")) == null) {
            failures.add(new Failure("IC-10", where, "body must be a non-blank string"));
        }
        if (!comment.has("renderedBody")) {
            failures.add(new Failure("IC-10", where, "renderedBody must be present (string or null)"));
        } else {
            JsonNode renderedBody = comment.get("renderedBody");
            if (!renderedBody.isNull() && !renderedBody.isTextual()) {
                failures.add(new Failure("IC-10", where, "renderedBody must be a string or null"));
            }
        }
    }

    private static void checkForms(List<Failure> failures, Path projectDir) {
        Path formsFile = projectDir.resolve(PackageFiles.FORMS);
        Path selectorsFile = projectDir.resolve(PackageFiles.FORM_SELECTORS);
        boolean formsPresent = Files.isRegularFile(formsFile);
        boolean selectorsPresent = Files.isRegularFile(selectorsFile);
        if (!formsPresent && !selectorsPresent) {
            // Pre-P6-71 packages omit both files; P6-72 imports treat that as no forms.
            return;
        }
        if (formsPresent != selectorsPresent) {
            failures.add(new Failure(
                    "IC-9",
                    location(projectDir, formsPresent ? PackageFiles.FORM_SELECTORS : PackageFiles.FORMS),
                    "forms.jsonl and form-selectors.jsonl must both be present or both absent"));
            return;
        }
        Set<String> formIds = new HashSet<>();
        List<JsonNode> forms = readJsonlObjects(failures, projectDir, PackageFiles.FORMS, "IC-9");
        if (forms == null) {
            return;
        }
        for (int index = 0; index < forms.size(); index++) {
            checkFormLine(failures, projectDir, formIds, forms.get(index), index + 1);
        }
        List<JsonNode> selectors = readJsonlObjects(failures, projectDir, PackageFiles.FORM_SELECTORS, "IC-9");
        if (selectors == null) {
            return;
        }
        for (int index = 0; index < selectors.size(); index++) {
            checkSelectorLine(failures, projectDir, formIds, selectors.get(index), index + 1);
        }
    }

    private static void checkFormLine(
            List<Failure> failures, Path projectDir, Set<String> formIds, JsonNode line, int lineNumber) {
        String where = location(projectDir, PackageFiles.FORMS) + ":line " + lineNumber;
        String formId = text(line.get("formId"));
        if (formId == null || !UUID.matcher(formId).matches()) {
            failures.add(new Failure("IC-9", where, "formId must be a UUID"));
            return;
        }
        JsonNode ordinal = line.get("ordinal");
        if (ordinal == null || !ordinal.isIntegralNumber() || !ordinal.canConvertToInt()) {
            failures.add(new Failure("IC-9", where, "ordinal must be an integer"));
        } else if (ordinal.intValue() < 0) {
            failures.add(new Failure("IC-9", where, "ordinal must be non-negative"));
        }
        JsonNode descriptor = line.get("formDescriptor");
        if (descriptor == null || !descriptor.isObject()) {
            failures.add(new Failure("IC-9", where, "formDescriptor must be an object"));
        } else {
            String descriptorId = text(descriptor.get("formId"));
            if (descriptorId == null || !formId.equals(descriptorId)) {
                failures.add(new Failure("IC-9", where, "formId must equal formDescriptor.formId"));
            }
        }
        if (!formIds.add(formId)) {
            failures.add(new Failure("IC-9", where, "duplicate formId " + formId));
        }
    }

    private static void checkSelectorLine(
            List<Failure> failures, Path projectDir, Set<String> formIds, JsonNode line, int lineNumber) {
        String where = location(projectDir, PackageFiles.FORM_SELECTORS) + ":line " + lineNumber;
        String formId = text(line.get("formId"));
        if (formId == null || !UUID.matcher(formId).matches()) {
            failures.add(new Failure("IC-9", where, "formId must be a UUID"));
            return;
        }
        JsonNode criteria = line.get("criteria");
        if (criteria == null || !criteria.isObject()) {
            failures.add(new Failure("IC-9", where, "criteria must be an object"));
        }
        if (!formIds.contains(formId)) {
            failures.add(new Failure("IC-9", where, "formId " + formId + " is not listed in forms.jsonl"));
        }
    }

    private static List<JsonNode> readJsonlObjects(List<Failure> failures, Path projectDir, String name, String rule) {
        Path file = projectDir.resolve(name);
        String location = location(projectDir, name);
        List<String> lines = readLines(file);
        List<JsonNode> objects = new ArrayList<>();
        boolean readable = true;
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index);
            if (line.isEmpty()) {
                continue;
            }
            try {
                JsonNode node = JSON.readTree(line);
                if (!node.isObject()) {
                    throw new IllegalArgumentException("not an object");
                }
                objects.add(node);
            } catch (IOException | IllegalArgumentException exception) {
                failures.add(new Failure(rule, location + ":line " + (index + 1), "not a JSON object"));
                readable = false;
            }
        }
        return readable ? objects : null;
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        String value = node.asText();
        return value.isBlank() ? null : value;
    }

    private static void checkChecksums(List<Failure> failures, Path projectDir) {
        Path sums = projectDir.resolve(PackageFiles.CHECKSUMS);
        String location = location(projectDir, PackageFiles.CHECKSUMS);
        if (!Files.isRegularFile(sums)) {
            failures.add(new Failure("IC-1", location, "file is missing"));
            return;
        }
        List<String> lines = readLines(sums);
        Map<String, String> listed = new LinkedHashMap<>();
        for (int index = 0; index < lines.size(); index++) {
            parseChecksumLine(failures, projectDir, location, listed, lines.get(index), index + 1);
        }
        for (String name : PackageFiles.REQUIRED) {
            if (!listed.containsKey(name)) {
                failures.add(new Failure("IC-1", location(projectDir, name), "missing from SHA256SUMS"));
            }
        }
        // Pre-P6-71 / pre-P6-80 packages omit optional metadata files; require them in SHA256SUMS
        // only when present on disk.
        for (String name : PackageFiles.OPTIONAL_CHECKED) {
            if (Files.isRegularFile(projectDir.resolve(name)) && !listed.containsKey(name)) {
                failures.add(new Failure("IC-1", location(projectDir, name), "missing from SHA256SUMS"));
            }
        }
    }

    private static void parseChecksumLine(
            List<Failure> failures,
            Path projectDir,
            String location,
            Map<String, String> listed,
            String line,
            int lineNumber) {
        if (line.isEmpty()) {
            return;
        }
        int split = line.indexOf("  ");
        if (split != 64 || !SHA256.matcher(line.substring(0, split)).matches()) {
            failures.add(new Failure("IC-1", location + ":line " + lineNumber, "malformed checksum line"));
            return;
        }
        String hash = line.substring(0, split);
        String name = line.substring(split + 2);
        if (name.isBlank() || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.contains("..")) {
            failures.add(new Failure("IC-1", location + ":line " + lineNumber, "entry is not a bare file name"));
            return;
        }
        String previous = listed.put(name, hash);
        if (previous != null && !previous.equals(hash)) {
            failures.add(new Failure("IC-1", location, "conflicting checksums for " + name));
        }
        Path file = projectDir.resolve(name);
        if (!Files.isRegularFile(file)) {
            failures.add(new Failure("IC-1", location(projectDir, name), "file is missing"));
            return;
        }
        try {
            if (!hash.equals(PackageFiles.sha256(file))) {
                failures.add(new Failure("IC-1", location(projectDir, name), "SHA-256 mismatch"));
            }
        } catch (IOException exception) {
            throw new UncheckedIOException("cannot hash " + file, exception);
        }
    }

    private static void checkFormat(List<Failure> failures, Path projectDir, JsonNode manifest) {
        JsonNode version = manifest.get("formatVersion");
        if (version == null
                || !version.isIntegralNumber()
                || !version.canConvertToLong()
                || version.longValue() != 1L) {
            failures.add(new Failure("IC-2", location(projectDir, PackageFiles.MANIFEST), "formatVersion must be 1"));
        }
    }

    private static void checkRevisionNumbers(
            List<Failure> failures, Path projectDir, JsonNode manifest, List<JsonNode> revisions) {
        String location = location(projectDir, PackageFiles.REVISIONS);
        Long head = integral(manifest.path("stats").get("headRevision"));
        if (revisions.isEmpty()) {
            if (head == null) {
                failures.add(new Failure(
                        "IC-3", location(projectDir, PackageFiles.MANIFEST), "headRevision must be an integer"));
            } else if (head != 0) {
                failures.add(new Failure("IC-3", location, "empty log requires headRevision 0"));
            }
            return;
        }
        for (int index = 0; index < revisions.size(); index++) {
            JsonNode rev = revisions.get(index).get("rev");
            long expected = index + 1L;
            if (rev == null || !rev.isIntegralNumber() || rev.asLong() != expected) {
                failures.add(new Failure(
                        "IC-3",
                        location + ":line " + (index + 1),
                        "revision numbers must start at 1 and increase by 1"));
                return;
            }
        }
        long last = revisions.get(revisions.size() - 1).get("rev").asLong();
        if (head == null) {
            failures.add(new Failure(
                    "IC-3", location(projectDir, PackageFiles.MANIFEST), "headRevision must be an integer"));
        } else if (head != last) {
            failures.add(new Failure(
                    "IC-3",
                    location(projectDir, PackageFiles.MANIFEST),
                    "headRevision " + head + " does not equal last revision " + last));
        }
    }

    private static void checkChangeCount(
            List<Failure> failures, Path projectDir, JsonNode manifest, List<JsonNode> revisions) {
        Long expected = integral(manifest.path("stats").get("changeCount"));
        if (expected == null) {
            failures.add(
                    new Failure("IC-4", location(projectDir, PackageFiles.MANIFEST), "changeCount must be an integer"));
            return;
        }
        long actual = 0;
        for (int index = 0; index < revisions.size(); index++) {
            JsonNode changes = revisions.get(index).get("changes");
            if (changes == null || !changes.isArray()) {
                failures.add(new Failure(
                        "IC-4",
                        location(projectDir, PackageFiles.REVISIONS) + ":line " + (index + 1),
                        "changes must be an array"));
                return;
            }
            actual += changes.size();
        }
        if (actual != expected) {
            failures.add(new Failure(
                    "IC-4",
                    location(projectDir, PackageFiles.MANIFEST),
                    "changeCount " + expected + " does not equal " + actual));
        }
    }

    private static void checkChangeLines(
            List<Failure> failures, Path projectDir, JsonNode manifest, List<JsonNode> revisions) {
        Set<String> keys = ontologyKeys(failures, projectDir, manifest);
        FunctionalOfn syntax = new FunctionalOfn();
        for (JsonNode revision : revisions) {
            JsonNode changes = revision.get("changes");
            if (changes == null || !changes.isArray()) {
                continue;
            }
            long rev = revision.path("rev").asLong();
            for (int index = 0; index < changes.size(); index++) {
                checkOneChange(failures, projectDir, syntax, keys, rev, index, changes.get(index));
            }
        }
    }

    private static Set<String> ontologyKeys(List<Failure> failures, Path projectDir, JsonNode manifest) {
        JsonNode ontologies = manifest.get("ontologies");
        Set<String> keys = new HashSet<>();
        if (ontologies == null || !ontologies.isArray()) {
            failures.add(
                    new Failure("IC-5", location(projectDir, PackageFiles.MANIFEST), "ontologies must be an array"));
            return keys;
        }
        for (JsonNode ontology : ontologies) {
            JsonNode key = ontology.get("key");
            if (key != null && key.isTextual()) {
                keys.add(key.asText());
            }
        }
        return keys;
    }

    private static void checkOneChange(
            List<Failure> failures,
            Path projectDir,
            FunctionalOfn syntax,
            Set<String> keys,
            long rev,
            int index,
            JsonNode changeNode) {
        String where = location(projectDir, PackageFiles.REVISIONS) + ":rev " + rev + " changeIndex " + index;
        if (changeNode == null || !changeNode.isTextual()) {
            failures.add(new Failure("IC-6", where, "change must be a string"));
            return;
        }
        String[] parts = changeNode.asText().split("\t", 4);
        if (parts.length != 4) {
            failures.add(new Failure("IC-6", where, "change line must have op, kind, ontologyKey, and ofn"));
            return;
        }
        if (!keys.contains(parts[2])) {
            failures.add(new Failure("IC-5", where, "ontology key " + parts[2] + " is not registered"));
        }
        try {
            parse(syntax, parts[0], parts[1], parts[3]);
        } catch (IllegalArgumentException exception) {
            failures.add(new Failure("IC-6", where, detail(exception)));
        }
    }

    private static void parse(FunctionalOfn syntax, String op, String kind, String ofn) {
        switch (kind) {
            case "AXIOM" -> {
                requireAddOrRemove(op);
                syntax.parseAxiom(ofn);
            }
            case "ANNOTATION" -> {
                requireAddOrRemove(op);
                syntax.parseAnnotation(ofn);
            }
            case "IMPORT" -> {
                requireAddOrRemove(op);
                angleIri(ofn);
            }
            case "ONTOLOGY" -> ontologyOfn(op, ofn);
            default -> throw new IllegalArgumentException("unknown change kind: " + kind);
        }
    }

    private static void requireAddOrRemove(String op) {
        if (!"+".equals(op) && !"-".equals(op)) {
            throw new IllegalArgumentException("op must be + or -");
        }
    }

    private static void ontologyOfn(String op, String ofn) {
        if (!"+".equals(op)) {
            throw new IllegalArgumentException("ONTOLOGY changes cannot be removed (ADR-011)");
        }
        if ("-".equals(ofn)) {
            return;
        }
        String[] tokens = ofn.split(" ", -1);
        if (tokens.length < 1 || tokens.length > 2) {
            throw new IllegalArgumentException("ontology id must be '-' or one or two IRIs");
        }
        for (String token : tokens) {
            angleIri(token);
        }
    }

    private static void angleIri(String ofn) {
        if (ofn.length() < 3 || ofn.charAt(0) != '<' || ofn.charAt(ofn.length() - 1) != '>') {
            throw new IllegalArgumentException("IRI must be wrapped in angle brackets");
        }
        String text = ofn.substring(1, ofn.length() - 1);
        if (text.isBlank()
                || text.indexOf('<') >= 0
                || text.indexOf('>') >= 0
                || text.indexOf(' ') >= 0
                || text.indexOf('\t') >= 0
                || text.indexOf('\n') >= 0
                || text.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("IRI cannot be written in angle brackets: " + text);
        }
        IRI.create(text);
    }

    private static JsonNode readManifest(List<Failure> failures, Path projectDir) {
        Path file = projectDir.resolve(PackageFiles.MANIFEST);
        if (!Files.isRegularFile(file)) {
            failures.add(new Failure("IC-2", location(projectDir, PackageFiles.MANIFEST), "file is missing"));
            return null;
        }
        try {
            return JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException exception) {
            failures.add(new Failure("IC-2", location(projectDir, PackageFiles.MANIFEST), "not JSON"));
            return null;
        }
    }

    private static List<JsonNode> readRevisions(List<Failure> failures, Path projectDir) {
        Path file = projectDir.resolve(PackageFiles.REVISIONS);
        String location = location(projectDir, PackageFiles.REVISIONS);
        if (!Files.isRegularFile(file)) {
            failures.add(new Failure("IC-3", location, "file is missing"));
            return null;
        }
        List<String> lines = readLines(file);
        List<JsonNode> revisions = new ArrayList<>();
        boolean readable = true;
        for (int index = 0; index < lines.size(); index++) {
            try {
                JsonNode node = JSON.readTree(lines.get(index));
                if (!node.isObject()) {
                    throw new IllegalArgumentException("not an object");
                }
                revisions.add(node);
            } catch (IOException | IllegalArgumentException exception) {
                failures.add(new Failure("IC-3", location + ":line " + (index + 1), "not a JSON object"));
                readable = false;
            }
        }
        return readable ? revisions : null;
    }

    private static List<String> readLines(Path file) {
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException("cannot read " + file, exception);
        }
    }

    private static Long integral(JsonNode node) {
        if (node == null || node.isMissingNode() || !node.isIntegralNumber() || !node.canConvertToLong()) {
            return null;
        }
        return node.longValue();
    }

    private static String location(Path projectDir, String name) {
        return "projects/" + projectDir.getFileName() + "/" + name;
    }

    private static String ioDetail(UncheckedIOException exception) {
        String message = exception.getMessage() == null ? "cannot read package" : exception.getMessage();
        Throwable cause = exception.getCause();
        if (cause == null || cause.getMessage() == null || message.contains(cause.getMessage())) {
            return message;
        }
        return message + ": " + cause.getMessage();
    }

    private static String detail(IllegalArgumentException exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return message;
    }

    /** One failed rule. {@code location} is a package-relative path, plus a revision when known. */
    public record Failure(String rule, String location, String detail) {}
}
