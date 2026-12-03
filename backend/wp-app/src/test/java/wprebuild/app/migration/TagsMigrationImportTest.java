package wprebuild.app.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import wprebuild.app.support.DatabaseTest;
import wprebuild.app.tag.EntityTag;
import wprebuild.app.tag.EntityTagRepository;
import wprebuild.app.tag.ProjectTag;
import wprebuild.app.tag.ProjectTagRepository;
import wprebuild.kernel.id.ProjectId;

/**
 * Imports {@code tags.jsonl} / {@code entity-tags.jsonl} from a migration package (P6-99 / BS-23).
 *
 * <p>Criteria jsonb is stored and never evaluated: getTags remains explicit-only.
 */
@DatabaseTest
class TagsMigrationImportTest {

    private static final ProjectId PROJECT = ProjectId.of("2f0b8a6e-6c1e-4c2d-9a51-0b5e0c3c1d11");

    private static final UUID TAG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private static final UUID TAG_B = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static final UUID TAG_ORPHAN = UUID.fromString("33333333-3333-3333-3333-333333333333");

    private static final String AMINO = "http://example.org/AminoAcid";

    private static final String HAS_PART = "http://example.org/hasPart";

    private static final String PEPTIDE = "http://example.org/Peptide";

    private static final String CLASS_CRITERIA = """
            [{"match":"CompositeCriteria","matchType":"ANY","criteria":[{"match":"EntityIsDeprecated"},{"match":"EntityTypeIsOneOf","types":["Class"]}]}]
            """.strip();

    private final ProjectMigrator migrator;

    private final ProjectTagRepository projectTags;

    private final EntityTagRepository entityTags;

    private final JdbcClient jdbc;

    TagsMigrationImportTest(
            ProjectMigrator migrator,
            ProjectTagRepository projectTags,
            EntityTagRepository entityTags,
            JdbcClient jdbc) {
        this.migrator = migrator;
        this.projectTags = projectTags;
        this.entityTags = entityTags;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void removeSampleProject() {
        deleteProject(PROJECT);
        deleteUserIfUnreferenced("alice");
        deleteUserIfUnreferenced("bob");
    }

    @Test
    void imports_catalogue_and_explicit_entity_tags_preserving_opaque_criteria(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeTags(
                projectDir,
                tagLine(TAG_A, "Deprecated", "Deprecated entities", "#ffffff", "#f0f0f0", CLASS_CRITERIA),
                tagLine(TAG_B, "Reviewed", "", "#000000", "#eeeeee", "[]"));
        writeEntityTags(
                projectDir,
                entityLine(AMINO, "Class", TAG_A, TAG_B),
                entityLine(HAS_PART, "ObjectProperty", TAG_B),
                entityLine(PEPTIDE, "Class", TAG_B));
        appendChecksums(projectDir);

        MigrationSummary summary = migrator.importPackage(packaged, false);

        List<ProjectTag> catalogue = projectTags.listByProject(PROJECT);
        assertThat(catalogue).extracting(ProjectTag::tagId).containsExactly(TAG_A, TAG_B);
        assertThat(catalogue).extracting(ProjectTag::label).containsExactly("Deprecated", "Reviewed");
        ProjectTag deprecated = projectTags.findById(PROJECT, TAG_A).orElseThrow();
        assertThat(deprecated.description()).isEqualTo("Deprecated entities");
        assertThat(deprecated.color()).isEqualTo("#ffffff");
        assertThat(deprecated.backgroundColor()).isEqualTo("#f0f0f0");
        assertThat(deprecated.criteriaJson()).contains("EntityIsDeprecated");
        assertThat(deprecated.criteriaJson()).contains("EntityTypeIsOneOf");
        assertThat(deprecated.criteriaJson()).contains("\"match\"");
        assertThat(projectTags.findById(PROJECT, TAG_B).orElseThrow().criteriaJson())
                .isEqualToIgnoringWhitespace("[]");

        assertThat(entityTags.listByEntity(PROJECT, AMINO, "Class"))
                .extracting(EntityTag::tagId)
                .containsExactly(TAG_A, TAG_B);
        assertThat(entityTags.listByEntity(PROJECT, HAS_PART, "ObjectProperty"))
                .extracting(EntityTag::tagId)
                .containsExactly(TAG_B);
        // Peptide is a Class, so TAG_A criteria would match it if MatchingEngine ran.
        assertThat(entityTags.listByEntity(PROJECT, PEPTIDE, "Class"))
                .extracting(EntityTag::tagId)
                .containsExactly(TAG_B);
        assertThat(entityTags.listByTagId(PROJECT, TAG_A))
                .extracting(EntityTag::entityIri)
                .containsExactly(AMINO);
        assertThat(summary.warnings())
                .noneMatch(warning -> warning.contains("tags.jsonl") || warning.contains("entity-tags.jsonl"));
    }

    @Test
    void empty_tag_files_succeed_and_store_nothing(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        Files.writeString(projectDir.resolve("tags.jsonl"), "", StandardCharsets.UTF_8);
        Files.writeString(projectDir.resolve("entity-tags.jsonl"), "", StandardCharsets.UTF_8);
        appendChecksums(projectDir);

        MigrationSummary summary = migrator.importPackage(packaged, false);

        assertThat(projectTags.listByProject(PROJECT)).isEmpty();
        assertThat(entityTags.listByTagId(PROJECT, TAG_A)).isEmpty();
        assertThat(summary.warnings())
                .noneMatch(warning -> warning.contains("tags.jsonl") || warning.contains("entity-tags.jsonl"));
    }

    @Test
    void old_package_without_tag_files_still_succeeds() {
        MigrationSummary summary = migrator.importPackage(samplePackage(), false);

        assertThat(projectTags.listByProject(PROJECT)).isEmpty();
        assertThat(entityTags.listByEntity(PROJECT, AMINO, "Class")).isEmpty();
        assertThat(summary.warnings())
                .noneMatch(warning -> warning.contains("tags.jsonl") || warning.contains("entity-tags.jsonl"));
    }

    @Test
    void damaged_tags_json_fails_with_ic12(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        Files.writeString(projectDir.resolve("tags.jsonl"), "{not-json\n", StandardCharsets.UTF_8);
        Files.writeString(projectDir.resolve("entity-tags.jsonl"), "", StandardCharsets.UTF_8);
        appendChecksums(projectDir);

        assertThatThrownBy(() -> migrator.importPackage(packaged, false))
                .isInstanceOf(InvalidMigrationPackageException.class)
                .satisfies(ex -> {
                    InvalidMigrationPackageException failure = (InvalidMigrationPackageException) ex;
                    assertThat(failure.failures())
                            .anySatisfy(item -> assertThat(item.rule()).isEqualTo("IC-12"));
                });
    }

    @Test
    void only_one_tags_file_fails_with_ic12(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeTags(projectDir, tagLine(TAG_A, "Alone", "", "#000000", "#ffffff", "[]"));
        appendChecksums(projectDir);

        assertThatThrownBy(() -> migrator.importPackage(packaged, false))
                .isInstanceOf(InvalidMigrationPackageException.class)
                .satisfies(ex -> {
                    InvalidMigrationPackageException failure = (InvalidMigrationPackageException) ex;
                    assertThat(failure.failures()).anySatisfy(item -> {
                        assertThat(item.rule()).isEqualTo("IC-12");
                        assertThat(item.detail()).contains("both");
                    });
                });
    }

    @Test
    void orphan_entity_tag_id_fails_with_ic12(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeTags(projectDir, tagLine(TAG_B, "Reviewed", "", "#000000", "#ffffff", "[]"));
        writeEntityTags(projectDir, entityLine(AMINO, "Class", TAG_ORPHAN));
        appendChecksums(projectDir);

        assertThatThrownBy(() -> migrator.importPackage(packaged, false))
                .isInstanceOf(InvalidMigrationPackageException.class)
                .satisfies(ex -> {
                    InvalidMigrationPackageException failure = (InvalidMigrationPackageException) ex;
                    assertThat(failure.failures()).anySatisfy(item -> {
                        assertThat(item.rule()).isEqualTo("IC-12");
                        assertThat(item.detail()).contains(TAG_ORPHAN.toString());
                    });
                });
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

    private static void writeTags(Path projectDir, String... lines) throws IOException {
        Files.writeString(projectDir.resolve("tags.jsonl"), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    private static void writeEntityTags(Path projectDir, String... lines) throws IOException {
        Files.writeString(
                projectDir.resolve("entity-tags.jsonl"), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    private static String tagLine(
            UUID tagId, String label, String description, String color, String backgroundColor, String criteriaJson) {
        return """
                {"tagId":"%s","label":"%s","description":"%s","color":"%s","backgroundColor":"%s","criteria":%s}
                """.formatted(tagId, label, description, color, backgroundColor, criteriaJson)
                .strip();
    }

    private static String entityLine(String entityIri, String entityType, UUID... tagIds) {
        StringBuilder ids = new StringBuilder("[");
        for (int index = 0; index < tagIds.length; index++) {
            if (index > 0) {
                ids.append(',');
            }
            ids.append('"').append(tagIds[index]).append('"');
        }
        ids.append(']');
        return """
                {"entityIri":"%s","entityType":"%s","tagIds":%s}
                """.formatted(entityIri, entityType, ids).strip();
    }

    private static void appendChecksums(Path projectDir) throws IOException {
        Path tags = projectDir.resolve("tags.jsonl");
        Path entityTags = projectDir.resolve("entity-tags.jsonl");
        Path sums = projectDir.resolve("SHA256SUMS");
        StringBuilder extra = new StringBuilder();
        if (Files.isRegularFile(tags)) {
            extra.append(sha256(tags)).append("  tags.jsonl\n");
        }
        if (Files.isRegularFile(entityTags)) {
            extra.append(sha256(entityTags)).append("  entity-tags.jsonl\n");
        }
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
