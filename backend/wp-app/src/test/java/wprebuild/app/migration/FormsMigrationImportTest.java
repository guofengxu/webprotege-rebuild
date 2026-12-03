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
import wprebuild.app.form.FormDescriptorRepository;
import wprebuild.app.form.FormDescriptorRow;
import wprebuild.app.form.FormSelectorRepository;
import wprebuild.app.form.FormSelectorRow;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;

/**
 * Imports {@code forms.jsonl} / {@code form-selectors.jsonl} from a migration package (P6-72).
 */
@DatabaseTest
class FormsMigrationImportTest {

    private static final ProjectId PROJECT = ProjectId.of("2f0b8a6e-6c1e-4c2d-9a51-0b5e0c3c1d11");

    private static final UUID FORM_A = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private static final UUID FORM_B = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static final UUID ORPHAN = UUID.fromString("99999999-9999-9999-9999-999999999999");

    private final ProjectMigrator migrator;

    private final FormDescriptorRepository descriptors;

    private final FormSelectorRepository selectors;

    private final JdbcClient jdbc;

    FormsMigrationImportTest(
            ProjectMigrator migrator,
            FormDescriptorRepository descriptors,
            FormSelectorRepository selectors,
            JdbcClient jdbc) {
        this.migrator = migrator;
        this.descriptors = descriptors;
        this.selectors = selectors;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void removeSampleProject() {
        deleteProject(PROJECT);
        deleteUserIfUnreferenced("alice");
        deleteUserIfUnreferenced("bob");
    }

    @Test
    void imports_forms_and_selectors_readable_from_repositories(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeForms(projectDir, formLine(FORM_A, 0, "Amino acid"), formLine(FORM_B, 1, "Mass"));
        writeSelectors(
                projectDir,
                selectorLine(FORM_A, entityTypeCriteria("Class")),
                selectorLine(FORM_B, entityTypeCriteria("NamedIndividual")));
        appendChecksums(projectDir);

        MigrationSummary summary = migrator.importPackage(packaged, false);

        List<FormDescriptorRow> forms = descriptors.listByProject(PROJECT);
        assertThat(forms).extracting(FormDescriptorRow::formId).containsExactly(FORM_A, FORM_B);
        assertThat(forms).extracting(FormDescriptorRow::ordinal).containsExactly(0, 1);
        assertThat(forms.get(0).descriptorJson()).contains("Amino acid");
        assertThat(forms.get(1).descriptorJson()).contains("Mass");

        List<FormSelectorRow> stored = selectors.listByProject(PROJECT);
        assertThat(stored).extracting(FormSelectorRow::formId).containsExactlyInAnyOrder(FORM_A, FORM_B);
        assertThat(selectors.find(PROJECT, FORM_A).orElseThrow().criteriaJson()).contains("EntityTypeIsOneOf");
        assertThat(summary.warnings())
                .noneMatch(warning -> warning.contains("unsupported criteria") || warning.contains("no matching form"));
    }

    @Test
    void old_package_without_forms_files_still_succeeds() {
        MigrationSummary summary = migrator.importPackage(samplePackage(), false);

        assertThat(descriptors.listByProject(PROJECT)).isEmpty();
        assertThat(selectors.listByProject(PROJECT)).isEmpty();
        assertThat(summary.warnings())
                .noneMatch(warning -> warning.contains("forms.jsonl") || warning.contains("form-selectors"));
    }

    @Test
    void damaged_forms_json_fails_with_ic9(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        Files.writeString(projectDir.resolve("forms.jsonl"), "{not-json\n", StandardCharsets.UTF_8);
        Files.writeString(projectDir.resolve("form-selectors.jsonl"), "", StandardCharsets.UTF_8);
        appendChecksums(projectDir);

        assertThatThrownBy(() -> migrator.importPackage(packaged, false))
                .isInstanceOf(InvalidMigrationPackageException.class)
                .satisfies(ex -> {
                    InvalidMigrationPackageException failure = (InvalidMigrationPackageException) ex;
                    assertThat(failure.failures())
                            .anySatisfy(item -> assertThat(item.rule()).isEqualTo("IC-9"));
                });
    }

    @Test
    void only_one_forms_file_fails_with_ic9(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeForms(projectDir, formLine(FORM_A, 0, "Alone"));
        appendChecksums(projectDir);

        assertThatThrownBy(() -> migrator.importPackage(packaged, false))
                .isInstanceOf(InvalidMigrationPackageException.class)
                .satisfies(ex -> {
                    InvalidMigrationPackageException failure = (InvalidMigrationPackageException) ex;
                    assertThat(failure.failures()).anySatisfy(item -> {
                        assertThat(item.rule()).isEqualTo("IC-9");
                        assertThat(item.detail()).contains("both");
                    });
                });
    }

    @Test
    void orphan_selector_is_skipped_with_a_warning(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeForms(projectDir, formLine(FORM_A, 0, "Kept"));
        writeSelectors(
                projectDir,
                selectorLine(FORM_A, entityTypeCriteria("Class")),
                selectorLine(ORPHAN, entityTypeCriteria("Class")));
        appendChecksums(projectDir);

        MigrationSummary summary = migrator.importPackage(packaged, false);

        assertThat(descriptors.listByProject(PROJECT))
                .extracting(FormDescriptorRow::formId)
                .containsExactly(FORM_A);
        assertThat(selectors.listByProject(PROJECT))
                .extracting(FormSelectorRow::formId)
                .containsExactly(FORM_A);
        assertThat(selectors.find(PROJECT, ORPHAN)).isEmpty();
        assertThat(summary.warnings())
                .anyMatch(warning -> warning.contains(ORPHAN.toString()) && warning.contains("no matching form"));
    }

    @Test
    void unsupported_criteria_nodes_produce_a_warning(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeForms(projectDir, formLine(FORM_A, 0, "Unsupported"));
        writeSelectors(projectDir, selectorLine(FORM_A, """
                        {"type":"CompositeCriteria","matchType":"ALL","criteria":[{"type":"InstanceOf","target":{"iri":"http://example.org/Thing"}}]}
                        """.strip()));
        appendChecksums(projectDir);

        MigrationSummary summary = migrator.importPackage(packaged, false);

        assertThat(selectors.find(PROJECT, FORM_A)).isPresent();
        assertThat(summary.warnings())
                .anyMatch(warning -> warning.contains(FORM_A.toString()) && warning.contains("unsupported criteria"));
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

    private static void writeForms(Path projectDir, String... lines) throws IOException {
        Files.writeString(projectDir.resolve("forms.jsonl"), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    private static void writeSelectors(Path projectDir, String... lines) throws IOException {
        Files.writeString(
                projectDir.resolve("form-selectors.jsonl"), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    private static String formLine(UUID formId, int ordinal, String label) {
        return """
                {"formId":"%s","ordinal":%d,"formDescriptor":{"formId":"%s","label":{"en":"%s"},"fields":[]}}
                """.formatted(formId, ordinal, formId, label).strip();
    }

    private static String selectorLine(UUID formId, String criteriaJson) {
        return "{\"formId\":\"%s\",\"criteria\":%s}".formatted(formId, criteriaJson);
    }

    private static String entityTypeCriteria(String type) {
        return """
                {"type":"CompositeCriteria","matchType":"ALL","criteria":[{"type":"EntityTypeIsOneOf","types":["%s"]}]}
                """.formatted(type).strip();
    }

    private static void appendChecksums(Path projectDir) throws IOException {
        Path forms = projectDir.resolve("forms.jsonl");
        Path selectors = projectDir.resolve("form-selectors.jsonl");
        Path sums = projectDir.resolve("SHA256SUMS");
        StringBuilder extra = new StringBuilder();
        if (Files.isRegularFile(forms)) {
            extra.append(sha256(forms)).append("  forms.jsonl\n");
        }
        if (Files.isRegularFile(selectors)) {
            extra.append(sha256(selectors)).append("  form-selectors.jsonl\n");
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
