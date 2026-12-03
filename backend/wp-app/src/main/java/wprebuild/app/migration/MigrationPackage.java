package wprebuild.app.migration;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.semanticweb.owlapi.model.IRI;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.ProjectRole;
import wprebuild.app.discussion.DiscussionStatus;
import wprebuild.app.watch.WatchType;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;

/** One validated migration package. Package-private: only the importer consumes it. */
record MigrationPackage(List<MigrationUser> users, List<MigrationProject> projects) {

    MigrationPackage {
        users = List.copyOf(Objects.requireNonNull(users, "users"));
        projects = List.copyOf(Objects.requireNonNull(projects, "projects"));
    }
}

/**
 * One {@code users.json} account. Password material is never copied; {@code discardedCredentials}
 * only records that a secret field was present and ignored.
 */
record MigrationUser(String username, String realName, String email, boolean discardedCredentials) {

    MigrationUser {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
        realName = realName == null ? "" : realName;
        if (email != null && email.isBlank()) {
            email = null;
        }
    }
}

/** One project role after collapsing a manifest assignment to the highest known role. */
record ImportedRole(String username, ProjectRole role) {

    ImportedRole {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
        Objects.requireNonNull(role, "role");
    }
}

/** Prefixes, roles, and raw legacy settings for one project. */
record ProjectMetadata(
        Map<String, String> prefixes,
        List<ImportedRole> roles,
        List<String> warnings,
        JsonNode crudRaw,
        JsonNode displayRaw) {

    private static final JsonMapper JSON = new JsonMapper();

    ProjectMetadata {
        prefixes = copyPrefixes(prefixes);
        roles = List.copyOf(Objects.requireNonNull(roles, "roles"));
        warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings"));
        crudRaw = copyNode(crudRaw);
        displayRaw = copyNode(displayRaw);
    }

    static ProjectMetadata empty() {
        return new ProjectMetadata(Map.of(), List.of(), List.of(), JSON.createObjectNode(), JSON.createObjectNode());
    }

    private static Map<String, String> copyPrefixes(Map<String, String> prefixes) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(prefixes, "prefixes")));
    }

    private static JsonNode copyNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return JSON.createObjectNode();
        }
        return node.deepCopy();
    }
}

/** One {@code forms.jsonl} row after IC-9 shape checks. */
record ImportedForm(UUID formId, int ordinal, String descriptorJson) {

    ImportedForm {
        Objects.requireNonNull(formId, "formId");
        if (ordinal < 0) {
            throw new IllegalArgumentException("ordinal must be non-negative");
        }
        Objects.requireNonNull(descriptorJson, "descriptorJson");
    }
}

/** One {@code form-selectors.jsonl} row after IC-9 shape checks (orphan formId allowed). */
record ImportedFormSelector(UUID formId, String criteriaJson) {

    ImportedFormSelector {
        Objects.requireNonNull(formId, "formId");
        Objects.requireNonNull(criteriaJson, "criteriaJson");
    }
}

/**
 * Forms payload when both interchange files are present. Empty lists mean the package has no forms.
 * Absent ({@link Optional#empty()}) means a pre-P6-71 package that omitted both files.
 */
record ImportedForms(List<ImportedForm> forms, List<ImportedFormSelector> selectors) {

    ImportedForms {
        forms = List.copyOf(Objects.requireNonNull(forms, "forms"));
        selectors = List.copyOf(Objects.requireNonNull(selectors, "selectors"));
    }
}

/** One {@code discussion-threads.jsonl} comment after IC-10 shape checks (package HTML ignored). */
record ImportedDiscussionComment(
        UUID commentId, String createdBy, Instant createdAt, Optional<Instant> updatedAt, String body, int position) {

    ImportedDiscussionComment {
        Objects.requireNonNull(commentId, "commentId");
        if (createdBy == null || createdBy.isBlank()) {
            throw new IllegalArgumentException("createdBy must not be blank");
        }
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("body must not be blank");
        }
        if (position < 0) {
            throw new IllegalArgumentException("position must be non-negative");
        }
    }
}

/** One {@code discussion-threads.jsonl} thread after IC-10 shape checks. */
record ImportedDiscussionThread(
        UUID threadId,
        String entityIri,
        String entityType,
        DiscussionStatus status,
        List<ImportedDiscussionComment> comments) {

    ImportedDiscussionThread {
        Objects.requireNonNull(threadId, "threadId");
        if (entityIri == null || entityIri.isBlank()) {
            throw new IllegalArgumentException("entityIri must not be blank");
        }
        if (entityType == null || entityType.isBlank()) {
            throw new IllegalArgumentException("entityType must not be blank");
        }
        Objects.requireNonNull(status, "status");
        comments = List.copyOf(Objects.requireNonNull(comments, "comments"));
    }
}

/** One {@code watches.jsonl} row after consumer-side shape checks (P6-91). */
record ImportedWatch(String userId, String entityIri, String entityType, WatchType watchType) {

    ImportedWatch {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId must not be blank");
        }
        if (entityIri == null || entityIri.isBlank()) {
            throw new IllegalArgumentException("entityIri must not be blank");
        }
        if (entityType == null || entityType.isBlank()) {
            throw new IllegalArgumentException("entityType must not be blank");
        }
        Objects.requireNonNull(watchType, "watchType");
    }
}

/**
 * Watches payload when the interchange file is present. Empty lists mean the package has no
 * watches. Absent ({@link Optional#empty()}) means a pre-P6-90 package that omitted the file.
 */
record ImportedWatches(List<ImportedWatch> watches, List<String> skippedWarnings) {

    ImportedWatches {
        watches = List.copyOf(Objects.requireNonNull(watches, "watches"));
        skippedWarnings = List.copyOf(Objects.requireNonNull(skippedWarnings, "skippedWarnings"));
    }
}

/** One {@code tags.jsonl} row after IC-12 shape checks. {@code criteriaJson} is opaque. */
record ImportedTag(
        UUID tagId, String label, String description, String color, String backgroundColor, String criteriaJson) {

    ImportedTag {
        Objects.requireNonNull(tagId, "tagId");
        if (label == null || label.isBlank()) {
            throw new IllegalArgumentException("label must not be blank");
        }
        Objects.requireNonNull(description, "description");
        if (color == null || color.isBlank()) {
            throw new IllegalArgumentException("color must not be blank");
        }
        if (backgroundColor == null || backgroundColor.isBlank()) {
            throw new IllegalArgumentException("backgroundColor must not be blank");
        }
        Objects.requireNonNull(criteriaJson, "criteriaJson");
    }
}

/** One {@code entity-tags.jsonl} row after IC-12 shape checks. */
record ImportedEntityTags(String entityIri, String entityType, List<UUID> tagIds) {

    ImportedEntityTags {
        if (entityIri == null || entityIri.isBlank()) {
            throw new IllegalArgumentException("entityIri must not be blank");
        }
        if (entityType == null || entityType.isBlank()) {
            throw new IllegalArgumentException("entityType must not be blank");
        }
        tagIds = List.copyOf(Objects.requireNonNull(tagIds, "tagIds"));
    }
}

/**
 * Tags payload when both interchange files are present. Empty lists mean the package has no tags.
 * Absent ({@link Optional#empty()}) means a pre-P6-98 package that omitted both files.
 */
record ImportedTags(List<ImportedTag> tags, List<ImportedEntityTags> entityTags) {

    ImportedTags {
        tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
        entityTags = List.copyOf(Objects.requireNonNull(entityTags, "entityTags"));
    }
}

/** One project directory after IC-1 through IC-6 (and IC-9 / IC-10 when those files are present). */
record MigrationProject(
        ProjectId projectId,
        String location,
        String displayName,
        String description,
        String owner,
        boolean inTrash,
        Instant createdAt,
        String createdBy,
        Instant modifiedAt,
        String modifiedBy,
        List<RegisteredOntology> ontologies,
        List<MigrationRevision> revisions,
        Path headFile,
        ProjectMetadata metadata,
        Optional<ImportedForms> forms,
        Optional<List<ImportedDiscussionThread>> discussions,
        Optional<ImportedWatches> watches,
        Optional<ImportedTags> tags) {

    MigrationProject {
        Objects.requireNonNull(projectId, "projectId");
        location = required(location, "location");
        displayName = blankToEmpty(displayName);
        description = blankToEmpty(description);
        owner = blankToEmpty(owner);
        Objects.requireNonNull(createdAt, "createdAt");
        createdBy = blankToEmpty(createdBy);
        Objects.requireNonNull(modifiedAt, "modifiedAt");
        modifiedBy = blankToEmpty(modifiedBy);
        ontologies = List.copyOf(Objects.requireNonNull(ontologies, "ontologies"));
        revisions = List.copyOf(Objects.requireNonNull(revisions, "revisions"));
        Objects.requireNonNull(headFile, "headFile");
        metadata = Objects.requireNonNull(metadata, "metadata");
        forms = Objects.requireNonNull(forms, "forms");
        Objects.requireNonNull(discussions, "discussions");
        discussions = discussions.map(list -> List.copyOf(Objects.requireNonNull(list, "discussions list")));
        watches = Objects.requireNonNull(watches, "watches");
        tags = Objects.requireNonNull(tags, "tags");
    }

    /** Usernames cited by the manifest, revision log, or discussion comments. */
    List<String> userNames() {
        Set<String> names = new LinkedHashSet<>();
        addUser(names, owner);
        addUser(names, createdBy);
        addUser(names, modifiedBy);
        for (MigrationRevision revision : revisions) {
            names.add(revision.user().value());
        }
        discussions.ifPresent(threads -> {
            for (ImportedDiscussionThread thread : threads) {
                for (ImportedDiscussionComment comment : thread.comments()) {
                    names.add(comment.createdBy());
                }
            }
        });
        return List.copyOf(names);
    }

    private static void addUser(Set<String> names, String userId) {
        if (!userId.isBlank()) {
            names.add(userId);
        }
    }

    private static String blankToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value;
    }
}

/** Ontology row from {@code manifest.ontologies}. */
record RegisteredOntology(OntologyKey key, Optional<IRI> ontologyIri, Optional<IRI> versionIri) {

    RegisteredOntology {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(ontologyIri, "ontologyIri");
        Objects.requireNonNull(versionIri, "versionIri");
        if (versionIri.isPresent() && ontologyIri.isEmpty()) {
            throw new IllegalArgumentException("version IRI requires an ontology IRI");
        }
    }

    DeclareOntology declare() {
        return new DeclareOntology(key, ontologyIri, versionIri);
    }
}

/** One {@code revisions.jsonl} object, already decoded with {@code OfnLines.decodeLine}. */
record MigrationRevision(
        RevisionNumber number, UserId user, Instant timestamp, String description, List<OntologyChange> changes) {

    MigrationRevision {
        Objects.requireNonNull(number, "number");
        if (number.isZero()) {
            throw new IllegalArgumentException("revision number must be greater than 0");
        }
        Objects.requireNonNull(user, "user");
        Objects.requireNonNull(timestamp, "timestamp");
        description = description == null ? "" : description;
        changes = List.copyOf(Objects.requireNonNull(changes, "changes"));
    }
}

/** Mutable parse scratch so a failed project is not returned. Not part of the package model. */
final class RevisionDraft {

    private final List<Long> numbers = new ArrayList<>();

    private final List<MigrationRevision> revisions = new ArrayList<>();

    private long changeCount;

    private boolean readable = true;

    void noteNumber(Long number) {
        numbers.add(number);
    }

    void countChanges(int changes) {
        if (changes < 0) {
            throw new IllegalArgumentException("change count must be >= 0");
        }
        changeCount += changes;
    }

    void add(MigrationRevision revision) {
        revisions.add(Objects.requireNonNull(revision, "revision"));
    }

    void unreadable() {
        readable = false;
    }

    boolean readable() {
        return readable;
    }

    List<Long> numbers() {
        return List.copyOf(numbers);
    }

    List<MigrationRevision> revisions() {
        return List.copyOf(revisions);
    }

    long changeCount() {
        return changeCount;
    }

    /** Every physical line was a revision object that decoded. */
    boolean complete() {
        return readable && revisions.size() == numbers.size();
    }
}
