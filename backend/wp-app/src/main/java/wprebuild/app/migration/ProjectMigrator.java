package wprebuild.app.migration;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.JdbcRoleAssignmentRepository;
import wprebuild.app.access.UserService;
import wprebuild.app.discussion.CommentRenderer;
import wprebuild.app.discussion.DiscussionComment;
import wprebuild.app.discussion.DiscussionThread;
import wprebuild.app.discussion.DiscussionThreadRepository;
import wprebuild.app.form.FormDescriptorRepository;
import wprebuild.app.form.FormDescriptorWrite;
import wprebuild.app.form.FormSelectorRepository;
import wprebuild.app.project.ProjectDetails;
import wprebuild.app.project.ProjectRepository;
import wprebuild.app.tag.EntityTagRepository;
import wprebuild.app.tag.ProjectTagRepository;
import wprebuild.app.tag.ProjectTagWrite;
import wprebuild.app.watch.WatchRepository;
import wprebuild.kernel.change.DeclareOntology;
import wprebuild.kernel.change.OntologyChange;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;
import wprebuild.kernel.revision.Revision;
import wprebuild.kernel.revision.RevisionLog;

/**
 * Writes a migration package straight into {@link RevisionLog}. The legacy log is authoritative, so
 * this does not go through {@code ChangePipeline}. IC-7 or IC-8 failure rolls the project back.
 * Forms (P6-72) are written via form repositories without {@code EDIT_FORMS}. Discussions (P6-81)
 * re-render comment bodies with {@link CommentRenderer} and never trust package HTML. Watches
 * (P6-91) upsert after users exist; illegal rows are skipped with warnings. Tags (P6-99) replace
 * the catalogue and explicit entity tags without MatchingEngine or tag domain events.
 */
@Service
public class ProjectMigrator {

    private static final Logger log = LoggerFactory.getLogger(ProjectMigrator.class);

    private static final JsonMapper JSON = new JsonMapper();

    private final MigrationPackageReader reader;

    private final ProjectRepository projects;

    private final RevisionLog revisions;

    private final UserService users;

    private final JdbcRoleAssignmentRepository roleAssignments;

    private final LegacySettingsConverter settings;

    private final FormDescriptorRepository formDescriptors;

    private final FormSelectorRepository formSelectors;

    private final DiscussionThreadRepository discussionThreads;

    private final WatchRepository watchRepository;

    private final ProjectTagRepository projectTags;

    private final EntityTagRepository entityTags;

    private final CommentRenderer commentRenderer;

    private final JdbcClient jdbc;

    private final TransactionTemplate transactions;

    public ProjectMigrator(
            MigrationPackageReader reader,
            ProjectRepository projects,
            RevisionLog revisions,
            UserService users,
            JdbcRoleAssignmentRepository roleAssignments,
            LegacySettingsConverter settings,
            FormDescriptorRepository formDescriptors,
            FormSelectorRepository formSelectors,
            DiscussionThreadRepository discussionThreads,
            WatchRepository watchRepository,
            ProjectTagRepository projectTags,
            EntityTagRepository entityTags,
            CommentRenderer commentRenderer,
            JdbcClient jdbc,
            PlatformTransactionManager transactions) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.revisions = Objects.requireNonNull(revisions, "revisions");
        this.users = Objects.requireNonNull(users, "users");
        this.roleAssignments = Objects.requireNonNull(roleAssignments, "roleAssignments");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.formDescriptors = Objects.requireNonNull(formDescriptors, "formDescriptors");
        this.formSelectors = Objects.requireNonNull(formSelectors, "formSelectors");
        this.discussionThreads = Objects.requireNonNull(discussionThreads, "discussionThreads");
        this.watchRepository = Objects.requireNonNull(watchRepository, "watchRepository");
        this.projectTags = Objects.requireNonNull(projectTags, "projectTags");
        this.entityTags = Objects.requireNonNull(entityTags, "entityTags");
        this.commentRenderer = Objects.requireNonNull(commentRenderer, "commentRenderer");
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.transactions = new TransactionTemplate(Objects.requireNonNull(transactions, "transactions"));
    }

    public MigrationSummary importPackage(Path packageDirectory, boolean replace) {
        MigrationPackage loaded = reader.read(packageDirectory);
        int projectCount = 0;
        int revisionCount = 0;
        int usersCreated = 0;
        List<String> warnings = new ArrayList<>(credentialWarnings(loaded.users()));
        warnings.forEach(warning -> log.warn("migration warning: {}", warning));
        if (loaded.projects().isEmpty()) {
            Integer created = transactions.execute(status -> importListedUsers(loaded.users()));
            return new MigrationSummary(0, 0, created == null ? 0 : created, warnings);
        }
        for (MigrationProject project : loaded.projects()) {
            Stored stored = transactions.execute(status -> importProject(project, loaded.users(), replace));
            if (stored == null) {
                throw new IllegalStateException("import returned no result for " + project.projectId());
            }
            projectCount++;
            revisionCount += stored.revisions();
            usersCreated += stored.usersCreated();
            warnings.addAll(stored.warnings());
            stored.warnings().forEach(warning -> log.warn("migration warning: {}", warning));
            log.info(
                    "imported project {} at revision {} ({} new users)",
                    project.projectId(),
                    stored.revisions(),
                    stored.usersCreated());
        }
        return new MigrationSummary(projectCount, revisionCount, usersCreated, warnings);
    }

    private Stored importProject(MigrationProject project, List<MigrationUser> listedUsers, boolean replace) {
        ProjectId projectId = project.projectId();
        if (projects.find(projectId).isPresent()) {
            if (!replace) {
                throw new InvalidMigrationPackageException(
                        List.of(new MigrationFailure("project", project.location(), "project already exists")));
            }
            deleteProject(projectId);
        }
        int created = importListedUsers(listedUsers);
        created += ensureUsers(project);
        projects.insert(new ProjectDetails(
                projectId,
                displayName(project),
                project.description(),
                actor(project.owner()),
                project.inTrash(),
                project.createdAt(),
                actor(project.createdBy()),
                project.modifiedAt(),
                actor(project.modifiedBy())));
        List<Revision> history = materialize(project);
        RevisionNumber expected = RevisionNumber.ZERO;
        for (Revision revision : history) {
            revisions.append(projectId, expected, revision);
            expected = revision.number();
        }
        List<MigrationFailure> failures = HeadEquivalence.check(readStored(projectId, history.size()), project);
        if (!failures.isEmpty()) {
            throw new InvalidMigrationPackageException(failures);
        }
        List<String> warnings = writeMetadata(project);
        warnings.addAll(writeForms(project));
        writeDiscussions(project);
        warnings.addAll(writeWatches(project));
        writeTags(project);
        return new Stored(history.size(), created, warnings);
    }

    /**
     * Profiles come from {@code users.json}. An account that already exists is left unchanged,
     * including its password hash. The package never supplies a password.
     */
    private int importListedUsers(List<MigrationUser> listedUsers) {
        int created = 0;
        for (MigrationUser listed : listedUsers) {
            if (users.findById(new UserId(listed.username())).isPresent()) {
                continue;
            }
            String displayName = listed.realName().isBlank() ? listed.username() : listed.realName();
            users.create(listed.username(), displayName, listed.email(), null, List.of());
            created++;
        }
        return created;
    }

    private static List<String> credentialWarnings(List<MigrationUser> listedUsers) {
        List<String> warnings = new ArrayList<>();
        for (MigrationUser listed : listedUsers) {
            if (listed.discardedCredentials()) {
                warnings.add("users.json: ignored password material for " + listed.username());
            }
        }
        return warnings;
    }

    private List<String> writeMetadata(MigrationProject project) {
        String where = project.location() + "/manifest.json";
        List<String> warnings = new ArrayList<>();
        for (String warning : project.metadata().warnings()) {
            warnings.add(where + ": " + warning);
        }
        OntologyKey target = project.ontologies().isEmpty()
                ? OntologyKey.of(1)
                : project.ontologies().get(0).key();
        ConvertedSettings converted = settings.convert(
                project.metadata().crudRaw(), project.metadata().displayRaw(), target);
        for (String warning : converted.warnings()) {
            warnings.add(where + ": " + warning);
        }
        for (ImportedRole role : project.metadata().roles()) {
            roleAssignments.assign(project.projectId(), new UserId(role.username()), role.role());
        }
        insertSetting(
                project.projectId(),
                "prefixes",
                settings.prefixesJson(project.metadata().prefixes()));
        insertSetting(project.projectId(), "new-entity", converted.newEntityJson());
        insertSetting(project.projectId(), "display-names", converted.displayNamesJson());
        return warnings;
    }

    /**
     * System migration path: clears and rewrites form tables from the package. Skipped when both
     * forms files are absent (pre-P6-71). Orphan selectors and unsupported criteria are warnings.
     */
    private List<String> writeForms(MigrationProject project) {
        Optional<ImportedForms> payload = project.forms();
        if (payload.isEmpty()) {
            return List.of();
        }
        ImportedForms imported = payload.get();
        List<FormDescriptorWrite> writes = new ArrayList<>(imported.forms().size());
        Set<UUID> formIds = new HashSet<>();
        for (ImportedForm form : imported.forms()) {
            formIds.add(form.formId());
            writes.add(new FormDescriptorWrite(form.formId(), form.descriptorJson()));
        }
        formDescriptors.replaceAll(project.projectId(), writes);
        List<String> warnings = new ArrayList<>();
        for (ImportedFormSelector selector : imported.selectors()) {
            String where = project.location() + "/" + FormsMigrationReader.FORM_SELECTORS;
            if (!formIds.contains(selector.formId())) {
                warnings.add(where + ": form selector for form "
                        + selector.formId()
                        + " on project "
                        + project.projectId()
                        + " has no matching form descriptor; skipping");
                continue;
            }
            formSelectors.save(project.projectId(), selector.formId(), selector.criteriaJson());
            if (!criteriaSupported(selector.criteriaJson())) {
                warnings.add(where + ": form selector for form "
                        + selector.formId()
                        + " on project "
                        + project.projectId()
                        + " contains unsupported criteria nodes (first-slice matcher only supports"
                        + " EntityTypeIsOneOf and SubClassOf); it will not match any entity at runtime");
            }
        }
        return warnings;
    }

    private static boolean criteriaSupported(String criteriaJson) {
        try {
            JsonNode root = JSON.readTree(criteriaJson);
            return FormCriteriaSupport.fullySupported(root);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * System migration path: clears and rewrites discussion tables from the package. Skipped when
     * the file is absent (pre-P6-80). Always re-renders {@code body} with {@link CommentRenderer}.
     */
    private void writeDiscussions(MigrationProject project) {
        Optional<List<ImportedDiscussionThread>> payload = project.discussions();
        if (payload.isEmpty()) {
            return;
        }
        discussionThreads.deleteByProject(project.projectId());
        for (ImportedDiscussionThread imported : payload.get()) {
            List<DiscussionComment> comments =
                    new ArrayList<>(imported.comments().size());
            for (ImportedDiscussionComment comment : imported.comments()) {
                comments.add(new DiscussionComment(
                        comment.commentId(),
                        imported.threadId(),
                        new UserId(comment.createdBy()),
                        comment.createdAt(),
                        comment.updatedAt(),
                        comment.body(),
                        commentRenderer.render(comment.body()),
                        comment.position()));
            }
            discussionThreads.saveThread(new DiscussionThread(
                    imported.threadId(),
                    project.projectId(),
                    imported.entityIri(),
                    imported.entityType(),
                    imported.status(),
                    comments));
        }
    }

    /**
     * System migration path: upserts watches after users exist. Skipped when the file is absent
     * (pre-P6-90). Illegal rows and missing users are warnings; the file does not fail.
     */
    private List<String> writeWatches(MigrationProject project) {
        Optional<ImportedWatches> payload = project.watches();
        if (payload.isEmpty()) {
            return List.of();
        }
        ImportedWatches imported = payload.get();
        List<String> warnings = new ArrayList<>(imported.skippedWarnings());
        int skipped = imported.skippedWarnings().size();
        for (ImportedWatch watch : imported.watches()) {
            UserId userId = new UserId(watch.userId());
            if (users.findById(userId).isEmpty()) {
                warnings.add(project.location()
                        + "/"
                        + WatchesMigrationReader.WATCHES
                        + ": user "
                        + watch.userId()
                        + " is not in users table");
                skipped++;
                continue;
            }
            watchRepository.upsert(
                    project.projectId(), userId, watch.entityIri(), watch.entityType(), watch.watchType());
        }
        if (skipped > 0) {
            warnings.add(project.location() + "/" + WatchesMigrationReader.WATCHES + ": skipped " + skipped
                    + " watch line(s)");
        }
        return warnings;
    }

    /**
     * System migration path: clears and rewrites tag tables from the package. Skipped when both
     * files are absent (pre-P6-98). Empty files still replace with zero tags. Criteria are stored
     * and never evaluated; MatchingEngine is not called.
     */
    private void writeTags(MigrationProject project) {
        Optional<ImportedTags> payload = project.tags();
        if (payload.isEmpty()) {
            return;
        }
        ImportedTags imported = payload.get();
        List<ProjectTagWrite> writes = new ArrayList<>(imported.tags().size());
        for (ImportedTag tag : imported.tags()) {
            writes.add(new ProjectTagWrite(
                    tag.tagId(),
                    tag.label(),
                    tag.description(),
                    tag.color(),
                    tag.backgroundColor(),
                    tag.criteriaJson()));
        }
        projectTags.replaceAll(project.projectId(), writes);
        for (ImportedEntityTags entity : imported.entityTags()) {
            entityTags.applyDiff(
                    project.projectId(),
                    entity.entityIri(),
                    entity.entityType(),
                    Set.of(),
                    Set.copyOf(entity.tagIds()));
        }
    }

    private void insertSetting(ProjectId projectId, String key, String json) {
        int stored =
                jdbc.sql("""
                        insert into project_settings (project_id, key, value)
                        values (?, ?, cast(? as jsonb))
                        """).param(projectId.value()).param(key).param(json).update();
        if (stored != 1) {
            throw new IllegalStateException("project setting was not stored");
        }
    }

    /**
     * Inserts {@link DeclareOntology} at the start of the revision that first mentions each key.
     * The manifest is the registry; the legacy lines do not carry that declaration.
     */
    private static List<Revision> materialize(MigrationProject project) {
        Map<OntologyKey, RegisteredOntology> byKey = new LinkedHashMap<>();
        for (RegisteredOntology ontology : project.ontologies()) {
            byKey.put(ontology.key(), ontology);
        }
        Set<OntologyKey> declared = new HashSet<>();
        List<Revision> history = new ArrayList<>();
        for (MigrationRevision revision : project.revisions()) {
            List<OntologyChange> prefix = new ArrayList<>();
            List<OntologyChange> body = new ArrayList<>();
            for (OntologyChange change : revision.changes()) {
                if (change instanceof DeclareOntology) {
                    declareFromManifest(prefix, declared, byKey, project, revision, change.ontology());
                    continue;
                }
                declareFromManifest(prefix, declared, byKey, project, revision, change.ontology());
                body.add(change);
            }
            List<OntologyChange> changes = new ArrayList<>(prefix.size() + body.size());
            changes.addAll(prefix);
            changes.addAll(body);
            history.add(new Revision(
                    revision.number(), revision.user(), revision.timestamp(), revision.description(), changes));
        }
        return history;
    }

    /** The manifest declaration wins. A declaration already in the legacy line is not stored again. */
    private static void declareFromManifest(
            List<OntologyChange> prefix,
            Set<OntologyKey> declared,
            Map<OntologyKey, RegisteredOntology> byKey,
            MigrationProject project,
            MigrationRevision revision,
            OntologyKey key) {
        if (!declared.add(key)) {
            return;
        }
        RegisteredOntology ontology = byKey.get(key);
        if (ontology == null) {
            throw new InvalidMigrationPackageException(List.of(new MigrationFailure(
                    "IC-5",
                    project.location() + "/revisions.jsonl:rev "
                            + revision.number().value(),
                    "ontology key " + key.value() + " is not registered")));
        }
        prefix.add(ontology.declare());
    }

    private List<OntologyChange> readStored(ProjectId projectId, int count) {
        List<OntologyChange> changes = new ArrayList<>();
        for (int number = 1; number <= count; number++) {
            int current = number;
            RevisionNumber revisionNumber = RevisionNumber.of(current);
            Revision stored = revisions
                    .get(projectId, revisionNumber)
                    .orElseThrow(() -> new IllegalStateException("missing revision " + current));
            changes.addAll(stored.changes());
        }
        return changes;
    }

    private int ensureUsers(MigrationProject project) {
        int created = 0;
        for (String userId : project.userNames()) {
            created += ensureUser(userId);
        }
        for (ImportedRole role : project.metadata().roles()) {
            created += ensureUser(role.username());
        }
        created += ensureUser(actor(project.owner()).value());
        created += ensureUser(actor(project.createdBy()).value());
        created += ensureUser(actor(project.modifiedBy()).value());
        return created;
    }

    /** Missing accounts cannot sign in until a password is set. Profiles come from users.json. */
    private int ensureUser(String userId) {
        UserId id = new UserId(userId);
        if (users.findById(id).isPresent()) {
            return 0;
        }
        users.create(id.value(), id.value(), null, null, List.of());
        return 1;
    }

    /**
     * {@code projects.owner} references {@code users}, and {@code ProjectText} rejects a blank name.
     * The sample manifest leaves both blank. A present manifest value is stored as given.
     */
    private static String displayName(MigrationProject project) {
        if (project.displayName().isBlank()) {
            return project.projectId().toString();
        }
        return project.displayName();
    }

    private static UserId actor(String userId) {
        if (userId == null || userId.isBlank()) {
            return UserId.SYSTEM;
        }
        return new UserId(userId);
    }

    private void deleteProject(ProjectId projectId) {
        jdbc.sql("delete from entity_tag where project_id = ?")
                .param(projectId.value())
                .update();
        jdbc.sql("delete from project_tag where project_id = ?")
                .param(projectId.value())
                .update();
        jdbc.sql("delete from entity_watch where project_id = ?")
                .param(projectId.value())
                .update();
        discussionThreads.deleteByProject(projectId);
        jdbc.sql("delete from outbox where project_id = ?")
                .param(projectId.value())
                .update();
        jdbc.sql("delete from revision_subjects where project_id = ?")
                .param(projectId.value())
                .update();
        jdbc.sql("delete from revisions where project_id = ?")
                .param(projectId.value())
                .update();
        jdbc.sql("delete from snapshots where project_id = ?")
                .param(projectId.value())
                .update();
        jdbc.sql("delete from role_assignments where project_id = ?")
                .param(projectId.value())
                .update();
        jdbc.sql("delete from project_settings where project_id = ?")
                .param(projectId.value())
                .update();
        jdbc.sql("delete from project_form_selector where project_id = ?")
                .param(projectId.value())
                .update();
        jdbc.sql("delete from project_form where project_id = ?")
                .param(projectId.value())
                .update();
        jdbc.sql("delete from projects where project_id = ?")
                .param(projectId.value())
                .update();
    }

    private record Stored(int revisions, int usersCreated, List<String> warnings) {}
}
