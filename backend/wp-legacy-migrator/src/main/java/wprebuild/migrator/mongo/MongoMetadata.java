package wprebuild.migrator.mongo;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** Loads mongoexport files and serves manifest / forms / discussion / watch / tag fragments for one project. */
public final class MongoMetadata {

    private final Map<String, ProjectDetailsReader.Document> details;
    private final Map<String, Map<String, String>> prefixes;
    private final Map<String, JsonNode> crudSettings;
    private final Map<String, List<Map<String, Object>>> roleAssignments;
    private final Map<String, List<Map<String, Object>>> forms;
    private final Map<String, List<Map<String, Object>>> formSelectors;
    private final Map<String, List<Map<String, Object>>> discussionThreads;
    private final Map<String, List<Map<String, Object>>> watches;
    private final Map<String, List<Map<String, Object>>> tags;
    private final Map<String, List<Map<String, Object>>> entityTags;
    private final List<Map<String, Object>> users;
    private final List<String> warnings;
    private final boolean loaded;

    private MongoMetadata(
            Map<String, ProjectDetailsReader.Document> details,
            Map<String, Map<String, String>> prefixes,
            Map<String, JsonNode> crudSettings,
            Map<String, List<Map<String, Object>>> roleAssignments,
            Map<String, List<Map<String, Object>>> forms,
            Map<String, List<Map<String, Object>>> formSelectors,
            Map<String, List<Map<String, Object>>> discussionThreads,
            Map<String, List<Map<String, Object>>> watches,
            Map<String, List<Map<String, Object>>> tags,
            Map<String, List<Map<String, Object>>> entityTags,
            List<Map<String, Object>> users,
            List<String> warnings,
            boolean loaded) {
        this.details = details;
        this.prefixes = prefixes;
        this.crudSettings = crudSettings;
        this.roleAssignments = roleAssignments;
        this.forms = forms;
        this.formSelectors = formSelectors;
        this.discussionThreads = discussionThreads;
        this.watches = watches;
        this.tags = tags;
        this.entityTags = entityTags;
        this.users = users;
        this.warnings = warnings;
        this.loaded = loaded;
    }

    public static MongoMetadata empty() {
        return new MongoMetadata(
                Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                List.of(), List.of(), false);
    }

    public static MongoMetadata load(Path directory) {
        Objects.requireNonNull(directory, "directory");
        if (!Files.isDirectory(directory)) {
            throw new IllegalArgumentException("mongo export directory is not a readable directory: " + directory);
        }
        List<String> warnings = new ArrayList<>();
        List<ProjectDetailsReader.Document> projectDetails =
                read(directory, ProjectDetailsReader.FILE_NAME, warnings, ProjectDetailsReader::read);
        List<UsersReader.Document> userDocuments = read(directory, UsersReader.FILE_NAME, warnings, UsersReader::read);
        List<RoleAssignmentsReader.Document> assignments =
                read(directory, RoleAssignmentsReader.FILE_NAME, warnings, RoleAssignmentsReader::read);
        List<PrefixDeclarationsReader.Document> prefixDocuments =
                read(directory, PrefixDeclarationsReader.FILE_NAME, warnings, PrefixDeclarationsReader::read);
        List<EntityCrudKitSettingsReader.Document> crudDocuments =
                read(directory, EntityCrudKitSettingsReader.FILE_NAME, warnings, EntityCrudKitSettingsReader::read);
        List<FormsReader.Document> formDocuments = read(directory, FormsReader.FILE_NAME, warnings, FormsReader::read);
        List<FormSelectorsReader.Document> selectorDocuments =
                read(directory, FormSelectorsReader.FILE_NAME, warnings, FormSelectorsReader::read);
        List<EntityDiscussionThreadsReader.Document> discussionDocuments =
                read(directory, EntityDiscussionThreadsReader.FILE_NAME, warnings, EntityDiscussionThreadsReader::read);
        List<WatchesReader.Document> watchDocuments =
                read(directory, WatchesReader.FILE_NAME, warnings, WatchesReader::read);
        List<TagsReader.Document> tagDocuments = read(directory, TagsReader.FILE_NAME, warnings, TagsReader::read);
        List<EntityTagsReader.Document> entityTagDocuments =
                read(directory, EntityTagsReader.FILE_NAME, warnings, EntityTagsReader::read);
        return assemble(
                projectDetails,
                userDocuments,
                assignments,
                prefixDocuments,
                crudDocuments,
                formDocuments,
                selectorDocuments,
                discussionDocuments,
                watchDocuments,
                tagDocuments,
                entityTagDocuments,
                warnings);
    }

    public boolean loaded() {
        return loaded;
    }

    public List<String> warnings() {
        return warnings;
    }

    public boolean hasDetails(String projectId) {
        return details.containsKey(projectId);
    }

    public Map<String, Object> details(String projectId) {
        ProjectDetailsReader.Document document = details.get(projectId);
        if (document == null) {
            return emptyDetails();
        }
        return document.manifestDetails();
    }

    public Map<String, String> prefixes(String projectId) {
        return prefixes.getOrDefault(projectId, Map.of());
    }

    public Map<String, Object> entityCrudKitSettings(String projectId) {
        return raw(crudSettings.getOrDefault(projectId, MongoJson.emptyObject()));
    }

    public Map<String, Object> displayNameSettings(String projectId) {
        ProjectDetailsReader.Document document = details.get(projectId);
        JsonNode settings = document == null ? MongoJson.emptyObject() : document.displayNameSettings();
        return raw(settings);
    }

    public List<Map<String, Object>> roleAssignments(String projectId) {
        return roleAssignments.getOrDefault(projectId, List.of());
    }

    public List<Map<String, Object>> forms(String projectId) {
        return forms.getOrDefault(projectId, List.of());
    }

    public List<Map<String, Object>> formSelectors(String projectId) {
        return formSelectors.getOrDefault(projectId, List.of());
    }

    public List<Map<String, Object>> discussionThreads(String projectId) {
        return discussionThreads.getOrDefault(projectId, List.of());
    }

    public List<Map<String, Object>> watches(String projectId) {
        return watches.getOrDefault(projectId, List.of());
    }

    public List<Map<String, Object>> tags(String projectId) {
        return tags.getOrDefault(projectId, List.of());
    }

    public List<Map<String, Object>> entityTags(String projectId) {
        return entityTags.getOrDefault(projectId, List.of());
    }

    public List<Map<String, Object>> users() {
        return users;
    }

    private static Map<String, Object> emptyDetails() {
        return new ProjectDetailsReader.Document("", "", "", "", false, 0L, "", 0L, "", MongoJson.emptyObject())
                .manifestDetails();
    }

    private static Map<String, Object> raw(JsonNode node) {
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("raw", node.deepCopy());
        return Collections.unmodifiableMap(wrapper);
    }

    private static <T> List<T> read(Path directory, String fileName, List<String> warnings, Reader<T> reader) {
        Path file = directory.resolve(fileName);
        if (!Files.exists(file)) {
            warnings.add("missing mongoexport file: " + fileName);
            return List.of();
        }
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("mongoexport file is not a readable file: " + file);
        }
        return reader.read(file);
    }

    private static MongoMetadata assemble(
            List<ProjectDetailsReader.Document> projectDetails,
            List<UsersReader.Document> userDocuments,
            List<RoleAssignmentsReader.Document> assignments,
            List<PrefixDeclarationsReader.Document> prefixDocuments,
            List<EntityCrudKitSettingsReader.Document> crudDocuments,
            List<FormsReader.Document> formDocuments,
            List<FormSelectorsReader.Document> selectorDocuments,
            List<EntityDiscussionThreadsReader.Document> discussionDocuments,
            List<WatchesReader.Document> watchDocuments,
            List<TagsReader.Document> tagDocuments,
            List<EntityTagsReader.Document> entityTagDocuments,
            List<String> warnings) {
        Map<String, ProjectDetailsReader.Document> details =
                firstByProject(projectDetails, ProjectDetailsReader.Document::projectId, "ProjectDetails", warnings);
        Map<String, PrefixDeclarationsReader.Document> prefixDocs = firstByProject(
                prefixDocuments, PrefixDeclarationsReader.Document::projectId, "PrefixDeclarations", warnings);
        Map<String, EntityCrudKitSettingsReader.Document> crudDocs = firstByProject(
                crudDocuments, EntityCrudKitSettingsReader.Document::projectId, "EntityCrudKitSettings", warnings);
        Map<String, Map<String, String>> prefixes = new LinkedHashMap<>();
        prefixDocs.forEach((projectId, document) -> prefixes.put(projectId, document.prefixes()));
        Map<String, JsonNode> crud = new LinkedHashMap<>();
        crudDocs.forEach((projectId, document) -> crud.put(projectId, document.raw()));
        Map<String, List<Map<String, Object>>> forms = formsByProject(formDocuments, warnings);
        Map<String, List<Map<String, Object>>> tags = tagsByProject(tagDocuments, warnings);
        return new MongoMetadata(
                Map.copyOf(details),
                freeze(prefixes),
                Map.copyOf(crud),
                roles(assignments, warnings),
                forms,
                selectorsByProject(selectorDocuments, forms, warnings),
                discussionsByProject(discussionDocuments, warnings),
                watchesByProject(watchDocuments, warnings),
                tags,
                entityTagsByProject(entityTagDocuments, tags, warnings),
                users(userDocuments, warnings),
                List.copyOf(warnings),
                true);
    }

    private static Map<String, List<Map<String, Object>>> discussionsByProject(
            List<EntityDiscussionThreadsReader.Document> documents, List<String> warnings) {
        Map<String, LinkedHashMap<String, EntityDiscussionThreadsReader.Document>> byProject = new LinkedHashMap<>();
        for (EntityDiscussionThreadsReader.Document document : documents) {
            LinkedHashMap<String, EntityDiscussionThreadsReader.Document> threads =
                    byProject.computeIfAbsent(document.projectId(), ignored -> new LinkedHashMap<>());
            if (threads.containsKey(document.threadId())) {
                warnings.add("duplicate EntityDiscussionThread '"
                        + document.threadId()
                        + "' for project "
                        + document.projectId());
                continue;
            }
            threads.put(document.threadId(), document);
        }
        Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
        byProject.forEach((projectId, threads) -> {
            List<EntityDiscussionThreadsReader.Document> ordered = new ArrayList<>(threads.values());
            ordered.sort(Comparator.comparing(EntityDiscussionThreadsReader.Document::threadId));
            List<Map<String, Object>> lines = new ArrayList<>(ordered.size());
            for (EntityDiscussionThreadsReader.Document document : ordered) {
                lines.add(Collections.unmodifiableMap(document.interchangeLine()));
            }
            result.put(projectId, List.copyOf(lines));
        });
        return Map.copyOf(result);
    }

    private static Map<String, List<Map<String, Object>>> watchesByProject(
            List<WatchesReader.Document> documents, List<String> warnings) {
        Map<String, LinkedHashMap<String, WatchesReader.Document>> byProject = new LinkedHashMap<>();
        for (WatchesReader.Document document : documents) {
            LinkedHashMap<String, WatchesReader.Document> projectWatches =
                    byProject.computeIfAbsent(document.projectId(), ignored -> new LinkedHashMap<>());
            String key = document.duplicateKey();
            if (projectWatches.containsKey(key)) {
                warnings.add("duplicate Watch for user '"
                        + document.userId()
                        + "' entity "
                        + document.entity().type()
                        + " "
                        + document.entity().iri()
                        + " on project "
                        + document.projectId());
                continue;
            }
            projectWatches.put(key, document);
        }
        Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
        byProject.forEach((projectId, projectWatches) -> {
            List<WatchesReader.Document> ordered = new ArrayList<>(projectWatches.values());
            ordered.sort(Comparator.comparing(WatchesReader.Document::userId)
                    .thenComparing(document -> document.entity().iri())
                    .thenComparing(document -> document.entity().type()));
            List<Map<String, Object>> lines = new ArrayList<>(ordered.size());
            for (WatchesReader.Document document : ordered) {
                lines.add(Collections.unmodifiableMap(document.interchangeLine()));
            }
            result.put(projectId, List.copyOf(lines));
        });
        return Map.copyOf(result);
    }

    private static Map<String, List<Map<String, Object>>> tagsByProject(
            List<TagsReader.Document> documents, List<String> warnings) {
        Map<String, LinkedHashMap<String, TagsReader.Document>> byId = new LinkedHashMap<>();
        Map<String, Set<String>> labels = new LinkedHashMap<>();
        for (TagsReader.Document document : documents) {
            LinkedHashMap<String, TagsReader.Document> projectTags =
                    byId.computeIfAbsent(document.projectId(), ignored -> new LinkedHashMap<>());
            if (projectTags.containsKey(document.tagId())) {
                warnings.add("duplicate Tag '" + document.tagId() + "' for project " + document.projectId());
                continue;
            }
            Set<String> projectLabels = labels.computeIfAbsent(document.projectId(), ignored -> new LinkedHashSet<>());
            if (!projectLabels.add(document.label())) {
                warnings.add("duplicate Tag label '" + document.label() + "' for project " + document.projectId());
                continue;
            }
            projectTags.put(document.tagId(), document);
        }
        Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
        byId.forEach((projectId, projectTags) -> {
            List<TagsReader.Document> ordered = new ArrayList<>(projectTags.values());
            ordered.sort(Comparator.comparing(TagsReader.Document::tagId));
            List<Map<String, Object>> lines = new ArrayList<>(ordered.size());
            for (TagsReader.Document document : ordered) {
                lines.add(Collections.unmodifiableMap(document.interchangeLine()));
            }
            result.put(projectId, List.copyOf(lines));
        });
        return Map.copyOf(result);
    }

    private static Map<String, List<Map<String, Object>>> entityTagsByProject(
            List<EntityTagsReader.Document> documents,
            Map<String, List<Map<String, Object>>> tags,
            List<String> warnings) {
        Map<String, Set<String>> tagIds = tagIdsByProject(tags);
        Map<String, LinkedHashMap<String, EntityTagsReader.Document>> byProject = new LinkedHashMap<>();
        for (EntityTagsReader.Document document : documents) {
            LinkedHashMap<String, EntityTagsReader.Document> projectEntities =
                    byProject.computeIfAbsent(document.projectId(), ignored -> new LinkedHashMap<>());
            String key = document.duplicateKey();
            if (projectEntities.containsKey(key)) {
                warnings.add("duplicate EntityTags for "
                        + document.entity().type()
                        + " "
                        + document.entity().iri()
                        + " on project "
                        + document.projectId());
                continue;
            }
            Set<String> known = tagIds.getOrDefault(document.projectId(), Set.of());
            List<String> kept = new ArrayList<>();
            for (String tagId : document.tagIds()) {
                if (!known.contains(tagId)) {
                    warnings.add("entity tag "
                            + tagId
                            + " on "
                            + document.entity().type()
                            + " "
                            + document.entity().iri()
                            + " of project "
                            + document.projectId()
                            + " is not in the project tag catalogue; skipping");
                    continue;
                }
                if (kept.contains(tagId)) {
                    warnings.add("duplicate tag id "
                            + tagId
                            + " on "
                            + document.entity().type()
                            + " "
                            + document.entity().iri()
                            + " of project "
                            + document.projectId());
                    continue;
                }
                kept.add(tagId);
            }
            // Remember the entity even when every id was dropped so a later row cannot replace it.
            projectEntities.put(key, new EntityTagsReader.Document(document.projectId(), document.entity(), kept));
        }
        Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
        byProject.forEach((projectId, projectEntities) -> {
            List<EntityTagsReader.Document> ordered = new ArrayList<>(projectEntities.values());
            ordered.sort(Comparator.comparing((EntityTagsReader.Document document) ->
                            document.entity().iri())
                    .thenComparing(document -> document.entity().type()));
            List<Map<String, Object>> lines = new ArrayList<>(ordered.size());
            for (EntityTagsReader.Document document : ordered) {
                if (document.tagIds().isEmpty()) {
                    continue;
                }
                lines.add(Collections.unmodifiableMap(document.interchangeLine()));
            }
            result.put(projectId, List.copyOf(lines));
        });
        return Map.copyOf(result);
    }

    private static Map<String, Set<String>> tagIdsByProject(Map<String, List<Map<String, Object>>> tags) {
        Map<String, Set<String>> byProject = new LinkedHashMap<>();
        tags.forEach((projectId, lines) -> {
            Set<String> ids = new LinkedHashSet<>();
            for (Map<String, Object> line : lines) {
                Object tagId = line.get("tagId");
                if (tagId instanceof String text && !text.isBlank()) {
                    ids.add(text);
                }
            }
            byProject.put(projectId, Set.copyOf(ids));
        });
        return Map.copyOf(byProject);
    }

    private static Map<String, List<Map<String, Object>>> formsByProject(
            List<FormsReader.Document> documents, List<String> warnings) {
        Map<String, LinkedHashMap<String, FormsReader.Document>> byProject = new LinkedHashMap<>();
        for (FormsReader.Document document : documents) {
            LinkedHashMap<String, FormsReader.Document> forms =
                    byProject.computeIfAbsent(document.projectId(), ignored -> new LinkedHashMap<>());
            if (forms.containsKey(document.formId())) {
                warnings.add("duplicate Form '" + document.formId() + "' for project " + document.projectId());
                continue;
            }
            forms.put(document.formId(), document);
        }
        Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
        byProject.forEach((projectId, forms) -> {
            List<FormsReader.Document> ordered = new ArrayList<>(forms.values());
            ordered.sort(
                    Comparator.comparingInt(FormsReader.Document::ordinal).thenComparing(FormsReader.Document::formId));
            List<Map<String, Object>> lines = new ArrayList<>(ordered.size());
            for (FormsReader.Document document : ordered) {
                Map<String, Object> line = new LinkedHashMap<>();
                line.put("formId", document.formId());
                line.put("ordinal", document.ordinal());
                line.put("formDescriptor", document.formDescriptor());
                lines.add(Collections.unmodifiableMap(line));
            }
            result.put(projectId, List.copyOf(lines));
        });
        return Map.copyOf(result);
    }

    private static Map<String, List<Map<String, Object>>> selectorsByProject(
            List<FormSelectorsReader.Document> documents,
            Map<String, List<Map<String, Object>>> forms,
            List<String> warnings) {
        Map<String, Set<String>> formIdsByProject = formIds(forms);
        Map<String, LinkedHashMap<String, FormSelectorsReader.Document>> byProject = new LinkedHashMap<>();
        for (FormSelectorsReader.Document document : documents) {
            Set<String> formIds = formIdsByProject.getOrDefault(document.projectId(), Set.of());
            if (!formIds.contains(document.formId())) {
                warnings.add("form selector for form "
                        + document.formId()
                        + " on project "
                        + document.projectId()
                        + " has no matching form descriptor; skipping");
                continue;
            }
            LinkedHashMap<String, FormSelectorsReader.Document> selectors =
                    byProject.computeIfAbsent(document.projectId(), ignored -> new LinkedHashMap<>());
            if (selectors.containsKey(document.formId())) {
                warnings.add("duplicate FormSelector '" + document.formId() + "' for project " + document.projectId());
                continue;
            }
            selectors.put(document.formId(), document);
            if (!FormCriteriaSupport.fullySupported(document.criteria())) {
                // BS-17: first-slice matcher ignores selectors with unsupported criteria nodes.
                warnings.add("form selector for form "
                        + document.formId()
                        + " on project "
                        + document.projectId()
                        + " contains unsupported criteria nodes (first-slice matcher only supports"
                        + " EntityTypeIsOneOf and SubClassOf); it will not match any entity at runtime");
            }
        }
        Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
        byProject.forEach((projectId, selectors) -> {
            List<Map<String, Object>> lines = new ArrayList<>(selectors.size());
            selectors.forEach((formId, document) -> {
                Map<String, Object> line = new LinkedHashMap<>();
                line.put("formId", formId);
                line.put("criteria", document.criteria());
                lines.add(Collections.unmodifiableMap(line));
            });
            result.put(projectId, List.copyOf(lines));
        });
        return Map.copyOf(result);
    }

    private static Map<String, Set<String>> formIds(Map<String, List<Map<String, Object>>> forms) {
        Map<String, Set<String>> byProject = new LinkedHashMap<>();
        forms.forEach((projectId, lines) -> {
            Set<String> ids = new LinkedHashSet<>();
            for (Map<String, Object> line : lines) {
                Object formId = line.get("formId");
                if (formId instanceof String text && !text.isBlank()) {
                    ids.add(text);
                }
            }
            byProject.put(projectId, Set.copyOf(ids));
        });
        return Map.copyOf(byProject);
    }

    private static List<Map<String, Object>> users(List<UsersReader.Document> documents, List<String> warnings) {
        Map<String, Map<String, Object>> users = new LinkedHashMap<>();
        for (UsersReader.Document document : documents) {
            if (users.containsKey(document.username())) {
                warnings.add("duplicate user '" + document.username() + "'");
                continue;
            }
            users.put(document.username(), document.manifestUser());
        }
        return List.copyOf(users.values());
    }

    private static Map<String, List<Map<String, Object>>> roles(
            List<RoleAssignmentsReader.Document> documents, List<String> warnings) {
        Map<String, LinkedHashMap<String, String>> highest = new LinkedHashMap<>();
        for (RoleAssignmentsReader.Document document : documents) {
            remember(highest, document, warnings);
        }
        Map<String, List<Map<String, Object>>> byProject = new LinkedHashMap<>();
        highest.forEach((projectId, users) -> byProject.put(projectId, assignments(users)));
        return Map.copyOf(byProject);
    }

    private static void remember(
            Map<String, LinkedHashMap<String, String>> highest,
            RoleAssignmentsReader.Document document,
            List<String> warnings) {
        RoleMapping.Collapsed collapsed = RoleMapping.collapse(document.assignedRoles());
        if (document.userName().isEmpty()) {
            warnings.add(noUser(document.projectId()));
            unknownRoles(warnings, "(no user)", document.projectId(), collapsed.unknownRoles());
            return;
        }
        String userName = document.userName().get();
        if (document.projectId().isEmpty()) {
            warnings.add("role assignment for user " + userName + " has no projectId");
            unknownRoles(warnings, userName, Optional.empty(), collapsed.unknownRoles());
            return;
        }
        String projectId = document.projectId().get();
        unknownRoles(warnings, userName, document.projectId(), collapsed.unknownRoles());
        if (collapsed.role().isEmpty()) {
            return;
        }
        highest.computeIfAbsent(projectId, ignored -> new LinkedHashMap<>())
                .merge(userName, collapsed.role().get(), RoleMapping::higher);
    }

    private static String noUser(Optional<String> projectId) {
        if (projectId.isEmpty()) {
            return "role assignment has no userName";
        }
        return "role assignment on project " + projectId.get() + " has no userName";
    }

    private static void unknownRoles(
            List<String> warnings, String userName, Optional<String> projectId, List<String> unknown) {
        for (String role : unknown) {
            if (projectId.isEmpty()) {
                warnings.add("unknown role '" + role + "' for user " + userName + " without a project");
            } else {
                warnings.add("unknown role '" + role + "' for user " + userName + " on project " + projectId.get());
            }
        }
    }

    private static List<Map<String, Object>> assignments(Map<String, String> users) {
        List<Map<String, Object>> assignments = new ArrayList<>();
        users.forEach((userName, role) -> {
            Map<String, Object> assignment = new LinkedHashMap<>();
            assignment.put("username", userName);
            assignment.put("roles", List.of(role));
            assignments.add(Collections.unmodifiableMap(assignment));
        });
        return List.copyOf(assignments);
    }

    private static <T> Map<String, T> firstByProject(
            List<T> documents, Function<T, String> projectId, String label, List<String> warnings) {
        Map<String, T> indexed = new LinkedHashMap<>();
        for (T document : documents) {
            String id = projectId.apply(document);
            if (indexed.containsKey(id)) {
                warnings.add("duplicate " + label + " for project " + id);
                continue;
            }
            indexed.put(id, document);
        }
        return indexed;
    }

    private static Map<String, Map<String, String>> freeze(Map<String, Map<String, String>> source) {
        Map<String, Map<String, String>> copy = new LinkedHashMap<>();
        source.forEach((projectId, prefixes) ->
                copy.put(projectId, Collections.unmodifiableMap(new LinkedHashMap<>(prefixes))));
        return Collections.unmodifiableMap(copy);
    }

    @FunctionalInterface
    private interface Reader<T> {
        List<T> read(Path file);
    }
}
