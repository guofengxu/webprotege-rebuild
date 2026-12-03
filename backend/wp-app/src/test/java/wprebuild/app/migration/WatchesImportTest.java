package wprebuild.app.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import wprebuild.app.support.DatabaseTest;
import wprebuild.app.watch.EntityWatch;
import wprebuild.app.watch.WatchRepository;
import wprebuild.app.watch.WatchType;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/**
 * Imports {@code watches.jsonl} from a migration package (P6-91 / BS-21).
 *
 * <p>Invalid rows are skipped with warnings; the rest of the file still imports.
 */
@DatabaseTest
class WatchesImportTest {

    private static final ProjectId PROJECT = ProjectId.of("2f0b8a6e-6c1e-4c2d-9a51-0b5e0c3c1d11");

    private static final String AMINO = "http://example.org/AminoAcid";

    private static final String HAS_PART = "http://example.org/hasPart";

    private final ProjectMigrator migrator;

    private final WatchRepository watches;

    private final JdbcClient jdbc;

    WatchesImportTest(ProjectMigrator migrator, WatchRepository watches, JdbcClient jdbc) {
        this.migrator = migrator;
        this.watches = watches;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void removeSampleProject() {
        deleteProject(PROJECT);
        deleteUserIfUnreferenced("alice");
        deleteUserIfUnreferenced("bob");
        deleteUserIfUnreferenced("ghost");
    }

    @Test
    void imports_watches_from_export_sample_shape(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeWatches(
                projectDir,
                watchLine("alice", AMINO, "Class", "ENTITY"),
                watchLine("bob", HAS_PART, "ObjectProperty", "BRANCH"));
        appendChecksum(projectDir);

        MigrationSummary summary = migrator.importPackage(packaged, false);

        List<EntityWatch> stored = watches.listByProject(PROJECT);
        assertThat(stored).hasSize(2);
        EntityWatch amino = watches.findByUserAndEntity(PROJECT, new UserId("alice"), AMINO, "Class")
                .orElseThrow();
        assertThat(amino.watchType()).isEqualTo(WatchType.ENTITY);
        EntityWatch hasPart = watches.findByUserAndEntity(PROJECT, new UserId("bob"), HAS_PART, "ObjectProperty")
                .orElseThrow();
        assertThat(hasPart.watchType()).isEqualTo(WatchType.BRANCH);
        assertThat(summary.warnings()).noneMatch(warning -> warning.contains("watches.jsonl"));
    }

    @Test
    void empty_watches_file_succeeds(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        Files.writeString(projectDir.resolve("watches.jsonl"), "", StandardCharsets.UTF_8);
        appendChecksum(projectDir);

        MigrationSummary summary = migrator.importPackage(packaged, false);

        assertThat(watches.listByProject(PROJECT)).isEmpty();
        assertThat(summary.warnings()).noneMatch(warning -> warning.contains("watches.jsonl"));
    }

    @Test
    void old_package_without_watches_file_still_succeeds() {
        MigrationSummary summary = migrator.importPackage(samplePackage(), false);

        assertThat(watches.listByProject(PROJECT)).isEmpty();
        assertThat(summary.warnings()).noneMatch(warning -> warning.contains("watches.jsonl"));
    }

    @Test
    void second_import_is_idempotent_by_unique_key(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeWatches(
                projectDir, watchLine("alice", AMINO, "Class", "ENTITY"), watchLine("alice", AMINO, "Class", "BRANCH"));
        appendChecksum(projectDir);

        migrator.importPackage(packaged, false);
        MigrationSummary second = migrator.importPackage(packaged, true);

        List<EntityWatch> stored = watches.listByProject(PROJECT);
        assertThat(stored).hasSize(1);
        assertThat(stored.get(0).userId().value()).isEqualTo("alice");
        assertThat(stored.get(0).entityIri()).isEqualTo(AMINO);
        assertThat(stored.get(0).watchType()).isEqualTo(WatchType.BRANCH);
        assertThat(second.warnings()).noneMatch(warning -> warning.contains("watches.jsonl"));
    }

    @Test
    void invalid_rows_are_skipped_with_warnings_and_the_file_still_imports(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeWatches(
                projectDir,
                watchLine("alice", AMINO, "Class", "ENTITY"),
                watchLine("alice", HAS_PART, "Class", "OTHER"),
                "{\"entityIri\":\"" + AMINO + "\",\"entityType\":\"Class\",\"watchType\":\"ENTITY\"}",
                watchLine("alice", "_:b1", "NamedIndividual", "ENTITY"),
                watchLine("alice", "not-an-absolute-iri", "Class", "ENTITY"),
                watchLine("alice", AMINO, "NotAnOwlType", "ENTITY"),
                watchLine("ghost", HAS_PART, "ObjectProperty", "BRANCH"),
                "{not-json",
                watchLine("bob", HAS_PART, "ObjectProperty", "BRANCH"));
        appendChecksum(projectDir);

        MigrationSummary summary = migrator.importPackage(packaged, false);

        List<EntityWatch> stored = watches.listByProject(PROJECT);
        assertThat(stored).hasSize(2);
        assertThat(watches.findByUserAndEntity(PROJECT, new UserId("alice"), AMINO, "Class"))
                .isPresent();
        assertThat(watches.findByUserAndEntity(PROJECT, new UserId("bob"), HAS_PART, "ObjectProperty"))
                .isPresent();
        assertThat(watches.listByUser(PROJECT, new UserId("ghost"))).isEmpty();

        List<String> watchWarnings = summary.warnings().stream()
                .filter(warning -> warning.contains("watches.jsonl"))
                .toList();
        assertThat(watchWarnings)
                .anyMatch(warning -> warning.contains("watchType"))
                .anyMatch(warning -> warning.contains("userId"))
                .anyMatch(warning -> warning.contains("anonymous"))
                .anyMatch(warning -> warning.contains("IRI") || warning.contains("iri"))
                .anyMatch(warning -> warning.contains("entityType") || warning.contains("entity type"))
                .anyMatch(warning -> warning.contains("ghost"))
                .anyMatch(warning -> warning.contains("JSON") || warning.contains("json"))
                .anyMatch(warning -> warning.contains("skipped") && warning.contains("7"));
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
        jdbc.sql("delete from entity_discussion_comment where thread_id in "
                        + "(select thread_id from entity_discussion_thread where project_id = ?)")
                .param(projectId.value())
                .update();
        jdbc.sql("delete from entity_discussion_thread where project_id = ?")
                .param(projectId.value())
                .update();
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

    private void deleteUserIfUnreferenced(String userId) {
        jdbc.sql("""
                        delete from users
                        where user_id = ?
                          and not exists (select 1 from projects where owner = users.user_id)
                          and not exists (select 1 from api_keys where user_id = users.user_id)
                          and not exists (select 1 from role_assignments where user_id = users.user_id)
                          and not exists (select 1 from entity_watch where user_id = users.user_id)
                        """).param(userId).update();
    }

    private static Path samplePackage() {
        Path fromModule = Path.of("..", "..", "testdata", "migration", "sample-package");
        if (Files.isDirectory(fromModule)) {
            return fromModule;
        }
        return Path.of("testdata", "migration", "sample-package");
    }

    private static Path copyPackage(Path source, Path target) throws IOException {
        try (Stream<Path> walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                Path dest = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(dest);
                } else {
                    Files.createDirectories(dest.getParent());
                    Files.copy(path, dest);
                }
            }
        }
        return target;
    }

    private static void writeWatches(Path projectDir, String... lines) throws IOException {
        Files.writeString(projectDir.resolve("watches.jsonl"), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    private static String watchLine(String userId, String entityIri, String entityType, String watchType) {
        return """
                {"userId":"%s","entityIri":"%s","entityType":"%s","watchType":"%s"}
                """.formatted(userId, entityIri, entityType, watchType).strip();
    }

    private static void appendChecksum(Path projectDir) throws IOException {
        Path watchesFile = projectDir.resolve("watches.jsonl");
        Path sums = projectDir.resolve("SHA256SUMS");
        String extra = sha256(watchesFile) + "  watches.jsonl\n";
        Files.writeString(sums, Files.readString(sums, StandardCharsets.UTF_8) + extra, StandardCharsets.UTF_8);
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(Files.readAllBytes(file));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
