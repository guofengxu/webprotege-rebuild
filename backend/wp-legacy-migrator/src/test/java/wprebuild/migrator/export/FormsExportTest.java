package wprebuild.migrator.export;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wprebuild.migrator.mongo.MongoMetadata;

/**
 * Forms / FormSelectors mongoexport → interchange files (P6-71). Unsupported selector nodes warn
 * because the first-slice matcher only evaluates EntityTypeIsOneOf and SubClassOf (BS-17).
 */
class FormsExportTest {

    private static final String PROJECT_ID = "2f0b8a6e-6c1e-4c2d-9a51-0b5e0c3c1d11";
    private static final String OTHER_PROJECT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String FORM_A = "11111111-1111-1111-1111-111111111111";
    private static final String FORM_B = "22222222-2222-2222-2222-222222222222";
    private static final String FORM_UNSUPPORTED = "33333333-3333-3333-3333-333333333333";
    private static final Instant EXPORTED_AT = Instant.parse("2026-11-05T08:00:00Z");

    private final ObjectMapper json = new ObjectMapper();
    private final Clock clock = Clock.fixed(EXPORTED_AT, ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    @Test
    void exports_forms_and_selectors_sorted_by_ordinal_and_warns_on_unsupported_criteria() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Forms.json"), forms(), StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("FormSelectors.json"), selectors(), StandardCharsets.UTF_8);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        Path projectDir = projectDir();
        List<JsonNode> forms = readJsonl(projectDir.resolve("forms.jsonl"));
        assertThat(forms).hasSize(3);
        assertThat(forms.get(0).get("formId").asText()).isEqualTo(FORM_A);
        assertThat(forms.get(0).get("ordinal").intValue()).isEqualTo(0);
        assertThat(forms.get(0).get("formDescriptor").get("formId").asText()).isEqualTo(FORM_A);
        assertThat(forms.get(0).get("formDescriptor").get("label").get("en").asText())
                .isEqualTo("Amino acid");
        assertThat(forms.get(0)
                        .get("formDescriptor")
                        .get("fields")
                        .get(0)
                        .get("control")
                        .get("type")
                        .asText())
                .isEqualTo("TEXT");
        assertThat(forms.get(1).get("formId").asText()).isEqualTo(FORM_B);
        assertThat(forms.get(1).get("ordinal").intValue()).isEqualTo(1);
        assertThat(forms.get(2).get("formId").asText()).isEqualTo(FORM_UNSUPPORTED);
        assertThat(forms.get(2).get("ordinal").intValue()).isEqualTo(2);

        List<JsonNode> selectors = readJsonl(projectDir.resolve("form-selectors.jsonl"));
        assertThat(selectors).hasSize(2);
        assertThat(selectors.get(0).get("formId").asText()).isEqualTo(FORM_A);
        assertThat(selectors.get(0).get("criteria").get("type").asText()).isEqualTo("CompositeCriteria");
        assertThat(selectors
                        .get(0)
                        .get("criteria")
                        .get("criteria")
                        .get(0)
                        .get("type")
                        .asText())
                .isEqualTo("EntityTypeIsOneOf");
        assertThat(selectors.get(1).get("formId").asText()).isEqualTo(FORM_UNSUPPORTED);
        assertThat(selectors
                        .get(1)
                        .get("criteria")
                        .get("criteria")
                        .get(0)
                        .get("type")
                        .asText())
                .isEqualTo("InstanceOf");

        assertChecksumsIncludeForms(projectDir);

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        JsonNode project = report.get("projects").get(0);
        assertThat(project.get("formCount").intValue()).isEqualTo(3);
        assertThat(project.get("formSelectorCount").intValue()).isEqualTo(2);
        assertThat(report.get("warnings").toString())
                .contains(FORM_UNSUPPORTED)
                .contains("EntityTypeIsOneOf")
                .contains("SubClassOf")
                .doesNotContain(FORM_A);
    }

    @Test
    void always_writes_empty_forms_files_when_mongo_has_no_forms() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Forms.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("FormSelectors.json"), "[]", StandardCharsets.UTF_8);

        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.load(mongo));

        Path projectDir = projectDir();
        assertThat(Files.readString(projectDir.resolve("forms.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertThat(Files.readString(projectDir.resolve("form-selectors.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertChecksumsIncludeForms(projectDir);

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        JsonNode project = report.get("projects").get(0);
        assertThat(project.get("formCount").intValue()).isZero();
        assertThat(project.get("formSelectorCount").intValue()).isZero();
        assertThat(report.get("warnings").toString())
                .doesNotContain("FormSelector")
                .doesNotContain("unsupported criteria");
    }

    @Test
    void writes_empty_forms_files_without_mongo_export_dir() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);

        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.empty());

        Path projectDir = projectDir();
        assertThat(Files.isRegularFile(projectDir.resolve("forms.jsonl"))).isTrue();
        assertThat(Files.isRegularFile(projectDir.resolve("form-selectors.jsonl")))
                .isTrue();
        assertThat(Files.readString(projectDir.resolve("forms.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertThat(Files.readString(projectDir.resolve("form-selectors.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertChecksumsIncludeForms(projectDir);

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        assertThat(report.get("projects").get(0).get("formCount").intValue()).isZero();
        assertThat(report.get("projects").get(0).get("formSelectorCount").intValue())
                .isZero();
    }

    @Test
    void missing_forms_mongoexport_warns_and_still_writes_empty_files() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("FormSelectors.json"), "[]", StandardCharsets.UTF_8);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        assertThat(Files.readString(projectDir().resolve("forms.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        assertThat(report.get("warnings").toString()).contains("Forms.json");
    }

    @Test
    void skips_orphan_selectors_with_a_warning() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Forms.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(
                mongo.resolve("FormSelectors.json"), """
                [{
                  "projectId": "%s",
                  "formId": "%s",
                  "criteria": {
                    "type": "CompositeCriteria",
                    "matchType": "ALL",
                    "criteria": [{"type": "EntityTypeIsOneOf", "types": ["Class"]}]
                  }
                }]
                """.formatted(PROJECT_ID, FORM_A), StandardCharsets.UTF_8);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        assertThat(Files.readString(projectDir().resolve("form-selectors.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        assertThat(report.get("projects").get(0).get("formSelectorCount").intValue())
                .isZero();
        assertThat(report.get("warnings").toString()).contains(FORM_A).contains("no matching form descriptor");
        assertThat(new PackageVerifier().check(outDir())).isEmpty();
    }

    @Test
    void package_verifier_accepts_exported_forms_and_rejects_orphan_selector() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Forms.json"), forms(), StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("FormSelectors.json"), selectors(), StandardCharsets.UTF_8);
        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.load(mongo));

        assertThat(new PackageVerifier().check(outDir())).isEmpty();

        Path projectDir = projectDir();
        Files.writeString(
                projectDir.resolve("form-selectors.jsonl"),
                "{\"formId\":\"99999999-9999-9999-9999-999999999999\",\"criteria\":{\"type\":\"CompositeCriteria\",\"matchType\":\"ALL\",\"criteria\":[]}}\n",
                StandardCharsets.UTF_8);
        rewriteChecksums(projectDir);

        assertThat(new PackageVerifier().check(outDir()))
                .anySatisfy(failure -> assertThat(failure.rule()).isEqualTo("IC-9"));
    }

    private void writeMinimalMongo(Path mongo) throws Exception {
        Files.writeString(mongo.resolve("ProjectDetails.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("Users.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("RoleAssignments.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("PrefixDeclarations.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("EntityCrudKitSettings.json"), "[]", StandardCharsets.UTF_8);
    }

    private static String forms() {
        return """
                [{
                  "projectId": "%s",
                  "ordinal": 1,
                  "formDescriptor": {
                    "formId": "%s",
                    "label": {"en": "Second"},
                    "fields": []
                  }
                }, {
                  "projectId": "%s",
                  "ordinal": 0,
                  "formDescriptor": {
                    "formId": "%s",
                    "label": {"en": "Amino acid"},
                    "fields": [{
                      "id": "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
                      "owlBinding": {"type": "PROPERTY", "property": "http://www.w3.org/2000/01/rdf-schema#comment"},
                      "label": {"en": "Comment"},
                      "fieldRun": "START",
                      "control": {
                        "type": "TEXT",
                        "placeholder": {"en": "Enter"},
                        "stringType": "SIMPLE_STRING",
                        "lineMode": "SINGLE_LINE"
                      },
                      "repeatability": "NON_REPEATABLE",
                      "optionality": "OPTIONAL",
                      "readOnly": false,
                      "initialExpansionState": "COLLAPSED",
                      "help": {}
                    }]
                  }
                }, {
                  "projectId": "%s",
                  "ordinal": 2,
                  "formDescriptor": {
                    "formId": "%s",
                    "label": {"en": "Person"},
                    "fields": []
                  }
                }, {
                  "projectId": "%s",
                  "ordinal": 0,
                  "formDescriptor": {
                    "formId": "%s",
                    "label": {"en": "Other project"},
                    "fields": []
                  }
                }]
                """.formatted(
                        PROJECT_ID, FORM_B, PROJECT_ID, FORM_A, PROJECT_ID, FORM_UNSUPPORTED, OTHER_PROJECT, FORM_A);
    }

    private static String selectors() {
        return """
                [{
                  "projectId": "%s",
                  "formId": "%s",
                  "criteria": {
                    "type": "CompositeCriteria",
                    "matchType": "ALL",
                    "criteria": [{
                      "type": "EntityTypeIsOneOf",
                      "types": ["Class"]
                    }, {
                      "type": "SubClassOf",
                      "target": "http://example.org/AminoAcid",
                      "filterType": "ALL"
                    }]
                  }
                }, {
                  "projectId": "%s",
                  "formId": "%s",
                  "criteria": {
                    "type": "CompositeCriteria",
                    "matchType": "ALL",
                    "criteria": [{
                      "type": "InstanceOf",
                      "target": "http://example.org/Person",
                      "filterType": "ALL"
                    }]
                  }
                }]
                """.formatted(PROJECT_ID, FORM_A, PROJECT_ID, FORM_UNSUPPORTED);
    }

    private List<JsonNode> readJsonl(Path file) throws Exception {
        String body = Files.readString(file, StandardCharsets.UTF_8);
        if (body.isEmpty()) {
            return List.of();
        }
        List<JsonNode> lines = new ArrayList<>();
        for (String line : body.split("\n", -1)) {
            if (line.isEmpty()) {
                continue;
            }
            lines.add(json.readTree(line));
        }
        return lines;
    }

    private static void assertChecksumsIncludeForms(Path projectDir) throws Exception {
        String sums = Files.readString(projectDir.resolve("SHA256SUMS"), StandardCharsets.UTF_8);
        assertThat(sums).contains("forms.jsonl").contains("form-selectors.jsonl");
        String expected = sha256(projectDir.resolve("manifest.json"))
                + "  manifest.json\n"
                + sha256(projectDir.resolve("revisions.jsonl"))
                + "  revisions.jsonl\n"
                + sha256(projectDir.resolve("head.ofn-lines.gz"))
                + "  head.ofn-lines.gz\n"
                + sha256(projectDir.resolve("forms.jsonl"))
                + "  forms.jsonl\n"
                + sha256(projectDir.resolve("form-selectors.jsonl"))
                + "  form-selectors.jsonl\n"
                + sha256(projectDir.resolve("discussion-threads.jsonl"))
                + "  discussion-threads.jsonl\n"
                + sha256(projectDir.resolve("watches.jsonl"))
                + "  watches.jsonl\n"
                + sha256(projectDir.resolve("tags.jsonl"))
                + "  tags.jsonl\n"
                + sha256(projectDir.resolve("entity-tags.jsonl"))
                + "  entity-tags.jsonl\n";
        assertThat(sums).isEqualTo(expected);
    }

    private static void rewriteChecksums(Path projectDir) throws Exception {
        StringBuilder sums = new StringBuilder();
        for (String name : List.of(
                "manifest.json",
                "revisions.jsonl",
                "head.ofn-lines.gz",
                "forms.jsonl",
                "form-selectors.jsonl",
                "discussion-threads.jsonl",
                "watches.jsonl",
                "tags.jsonl",
                "entity-tags.jsonl")) {
            sums.append(sha256(projectDir.resolve(name)))
                    .append("  ")
                    .append(name)
                    .append('\n');
        }
        Files.writeString(projectDir.resolve("SHA256SUMS"), sums.toString(), StandardCharsets.UTF_8);
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(Files.readAllBytes(file));
        return HexFormat.of().formatHex(digest.digest());
    }

    private Path emptyProject(String projectId) throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(
                dataDir.resolve("data-store").resolve("project-data").resolve(projectId));
        return dataDir;
    }

    private Path mongoDir() throws Exception {
        Path mongo = tempDir.resolve("mongo");
        Files.createDirectories(mongo);
        return mongo;
    }

    private Path outDir() {
        return tempDir.resolve("out");
    }

    private Path projectDir() {
        return outDir().resolve("projects").resolve(PROJECT_ID);
    }
}
