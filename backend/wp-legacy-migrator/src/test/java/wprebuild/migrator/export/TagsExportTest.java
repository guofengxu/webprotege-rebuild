package wprebuild.migrator.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
 * Tags / EntityTags mongoexport → tags.jsonl and entity-tags.jsonl (P6-98 / BS-23).
 *
 * <p>{@code criteria} is an opaque copy of the Mongo JSON array (RootCriteria {@code match}
 * discriminator). EntityTags flatten Morphia {@code entity.{type,iri}} plus {@code tags[]} to
 * {@code entityIri}, {@code entityType}, {@code tagIds}.
 */
class TagsExportTest {

    private static final String PROJECT_ID = "2f0b8a6e-6c1e-4c2d-9a51-0b5e0c3c1d11";
    private static final String OTHER_PROJECT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String TAG_A = "11111111-1111-1111-1111-111111111111";
    private static final String TAG_B = "22222222-2222-2222-2222-222222222222";
    private static final String TAG_ORPHAN = "33333333-3333-3333-3333-333333333333";
    private static final Instant EXPORTED_AT = Instant.parse("2026-11-05T08:00:00Z");

    private final ObjectMapper json = new ObjectMapper();
    private final Clock clock = Clock.fixed(EXPORTED_AT, ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    @Test
    void exports_tags_sorted_by_id_preserving_opaque_criteria_and_entity_tag_lists() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Tags.json"), tags(), StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("EntityTags.json"), entityTags(), StandardCharsets.UTF_8);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        Path projectDir = projectDir();
        List<JsonNode> tagLines = readJsonl(projectDir.resolve("tags.jsonl"));
        assertThat(tagLines).hasSize(2);

        JsonNode first = tagLines.get(0);
        assertThat(first.get("tagId").asText()).isEqualTo(TAG_A);
        assertThat(first.get("label").asText()).isEqualTo("Deprecated");
        assertThat(first.get("description").asText()).isEqualTo("Deprecated entities");
        assertThat(first.get("color").asText()).isEqualTo("#ffffff");
        assertThat(first.get("backgroundColor").asText()).isEqualTo("#f0f0f0");
        assertThat(first.has("projectId")).isFalse();
        assertThat(first.has("_id")).isFalse();
        JsonNode criteria = first.get("criteria");
        assertThat(criteria.isArray()).isTrue();
        assertThat(criteria).hasSize(1);
        assertThat(criteria.get(0).get("match").asText()).isEqualTo("CompositeCriteria");
        assertThat(criteria.get(0).get("matchType").asText()).isEqualTo("ANY");
        assertThat(criteria.get(0).get("criteria").get(0).get("match").asText()).isEqualTo("EntityIsDeprecated");
        assertThat(criteria.get(0).get("criteria").get(1).get("match").asText()).isEqualTo("EntityTypeIsOneOf");
        assertThat(criteria.get(0).get("criteria").get(1).get("types").get(0).asText())
                .isEqualTo("Class");

        JsonNode second = tagLines.get(1);
        assertThat(second.get("tagId").asText()).isEqualTo(TAG_B);
        assertThat(second.get("label").asText()).isEqualTo("Reviewed");
        assertThat(second.get("description").asText()).isEmpty();
        assertThat(second.get("criteria").isArray()).isTrue();
        assertThat(second.get("criteria")).isEmpty();

        List<JsonNode> entityLines = readJsonl(projectDir.resolve("entity-tags.jsonl"));
        assertThat(entityLines).hasSize(2);
        assertThat(entityLines.get(0).get("entityIri").asText()).isEqualTo("http://example.org/AminoAcid");
        assertThat(entityLines.get(0).get("entityType").asText()).isEqualTo("Class");
        assertThat(entityLines.get(0).get("tagIds"))
                .extracting(JsonNode::asText)
                .containsExactly(TAG_A, TAG_B);
        assertThat(entityLines.get(0).has("projectId")).isFalse();
        assertThat(entityLines.get(0).has("entity")).isFalse();
        assertThat(entityLines.get(0).has("tags")).isFalse();
        assertThat(entityLines.get(1).get("entityIri").asText()).isEqualTo("http://example.org/hasPart");
        assertThat(entityLines.get(1).get("entityType").asText()).isEqualTo("ObjectProperty");
        assertThat(entityLines.get(1).get("tagIds"))
                .extracting(JsonNode::asText)
                .containsExactly(TAG_B);

        assertChecksumsIncludeTags(projectDir);
        assertThat(new PackageVerifier().check(outDir())).isEmpty();

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        JsonNode project = report.get("projects").get(0);
        assertThat(project.get("tagCount").intValue()).isEqualTo(2);
        assertThat(project.get("entityTagCount").intValue()).isEqualTo(2);
        assertThat(report.get("warnings").toString())
                .doesNotContain("Tags.json")
                .doesNotContain("EntityTags");
    }

    @Test
    void always_writes_empty_tag_files_when_mongo_has_no_tags() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Tags.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("EntityTags.json"), "[]", StandardCharsets.UTF_8);

        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.load(mongo));

        Path projectDir = projectDir();
        assertThat(Files.readString(projectDir.resolve("tags.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertThat(Files.readString(projectDir.resolve("entity-tags.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertChecksumsIncludeTags(projectDir);

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        JsonNode project = report.get("projects").get(0);
        assertThat(project.get("tagCount").intValue()).isZero();
        assertThat(project.get("entityTagCount").intValue()).isZero();
        assertThat(report.get("warnings").toString())
                .doesNotContain("Tags.json")
                .doesNotContain("EntityTags");
    }

    @Test
    void writes_empty_tag_files_without_mongo_export_dir() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);

        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.empty());

        Path projectDir = projectDir();
        assertThat(Files.isRegularFile(projectDir.resolve("tags.jsonl"))).isTrue();
        assertThat(Files.isRegularFile(projectDir.resolve("entity-tags.jsonl"))).isTrue();
        assertThat(Files.readString(projectDir.resolve("tags.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertThat(Files.readString(projectDir.resolve("entity-tags.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertChecksumsIncludeTags(projectDir);
    }

    @Test
    void missing_tags_mongoexport_warns_and_still_writes_empty_files() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        assertThat(Files.readString(projectDir().resolve("tags.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertThat(Files.readString(projectDir().resolve("entity-tags.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        assertThat(report.get("warnings").toString()).contains("Tags.json").contains("EntityTags.json");
    }

    @Test
    void skips_other_projects_duplicate_keys_and_orphan_tag_ids() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(
                mongo.resolve("Tags.json"),
                """
                [{
                  "_id": "%s",
                  "projectId": "%s",
                  "label": "Reviewed",
                  "description": "",
                  "color": "#000000",
                  "backgroundColor": "#ffffff",
                  "criteria": []
                }, {
                  "_id": "%s",
                  "projectId": "%s",
                  "label": "Reviewed",
                  "description": "duplicate label",
                  "color": "#111111",
                  "backgroundColor": "#222222",
                  "criteria": []
                }, {
                  "_id": "%s",
                  "projectId": "%s",
                  "label": "Other",
                  "description": "",
                  "color": "#aaaaaa",
                  "backgroundColor": "#bbbbbb",
                  "criteria": []
                }]
                """.formatted(TAG_B, PROJECT_ID, TAG_A, PROJECT_ID, TAG_A, OTHER_PROJECT),
                StandardCharsets.UTF_8);
        Files.writeString(
                mongo.resolve("EntityTags.json"),
                """
                [{
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/Other"},
                  "tags": ["%s"]
                }, {
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/AminoAcid"},
                  "tags": ["%s", "%s"]
                }, {
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/AminoAcid"},
                  "tags": ["%s"]
                }]
                """.formatted(OTHER_PROJECT, TAG_A, PROJECT_ID, TAG_B, TAG_ORPHAN, PROJECT_ID, TAG_A),
                StandardCharsets.UTF_8);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        List<JsonNode> tagLines = readJsonl(projectDir().resolve("tags.jsonl"));
        assertThat(tagLines).hasSize(1);
        assertThat(tagLines.get(0).get("tagId").asText()).isEqualTo(TAG_B);
        assertThat(tagLines.get(0).get("label").asText()).isEqualTo("Reviewed");

        List<JsonNode> entityLines = readJsonl(projectDir().resolve("entity-tags.jsonl"));
        assertThat(entityLines).hasSize(1);
        assertThat(entityLines.get(0).get("entityIri").asText()).isEqualTo("http://example.org/AminoAcid");
        assertThat(entityLines.get(0).get("tagIds"))
                .extracting(JsonNode::asText)
                .containsExactly(TAG_B);

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        String warnings = report.get("warnings").toString();
        assertThat(warnings).contains("duplicate").contains("Reviewed");
        assertThat(warnings).contains(TAG_ORPHAN);
        assertThat(warnings).contains("duplicate EntityTags");
    }

    @Test
    void rejects_blank_entity_tag_id() throws Exception {
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Tags.json"), """
                [{
                  "_id": "%s",
                  "projectId": "%s",
                  "label": "Reviewed",
                  "description": "",
                  "color": "#000000",
                  "backgroundColor": "#ffffff",
                  "criteria": []
                }]
                """.formatted(TAG_B, PROJECT_ID), StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("EntityTags.json"), """
                [{
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/AminoAcid"},
                  "tags": [" "]
                }]
                """.formatted(PROJECT_ID), StandardCharsets.UTF_8);

        assertThatThrownBy(() -> MongoMetadata.load(mongo))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("blank");
    }

    @Test
    void first_all_orphan_entity_row_blocks_a_later_duplicate() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Tags.json"), """
                [{
                  "_id": "%s",
                  "projectId": "%s",
                  "label": "Reviewed",
                  "description": "",
                  "color": "#000000",
                  "backgroundColor": "#ffffff",
                  "criteria": []
                }]
                """.formatted(TAG_B, PROJECT_ID), StandardCharsets.UTF_8);
        Files.writeString(
                mongo.resolve("EntityTags.json"),
                """
                [{
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/AminoAcid"},
                  "tags": ["%s"]
                }, {
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/AminoAcid"},
                  "tags": ["%s"]
                }]
                """.formatted(PROJECT_ID, TAG_ORPHAN, PROJECT_ID, TAG_B),
                StandardCharsets.UTF_8);

        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.load(mongo));

        assertThat(readJsonl(projectDir().resolve("entity-tags.jsonl"))).isEmpty();
        String warnings = json.readTree(Files.readString(outDir().resolve("migration-report.json")))
                .get("warnings")
                .toString();
        assertThat(warnings).contains(TAG_ORPHAN).contains("duplicate EntityTags");
    }

    @Test
    void package_verifier_rejects_malformed_tag_line() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Tags.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("EntityTags.json"), "[]", StandardCharsets.UTF_8);
        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.load(mongo));

        Path projectDir = projectDir();
        Files.writeString(
                projectDir.resolve("tags.jsonl"),
                "{\"tagId\":\"not-a-uuid\",\"label\":\"X\",\"description\":\"\",\"color\":\"#000000\","
                        + "\"backgroundColor\":\"#ffffff\",\"criteria\":[]}\n",
                StandardCharsets.UTF_8);
        rewriteChecksums(projectDir);

        assertThat(new PackageVerifier().check(outDir()))
                .anySatisfy(failure -> assertThat(failure.rule()).isEqualTo("IC-12"));
    }

    private void writeMinimalMongo(Path mongo) throws Exception {
        Files.writeString(mongo.resolve("ProjectDetails.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("Users.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("RoleAssignments.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("PrefixDeclarations.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("EntityCrudKitSettings.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("Forms.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("FormSelectors.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("EntityDiscussionThreads.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("Watches.json"), "[]", StandardCharsets.UTF_8);
    }

    private static String tags() {
        return """
                [{
                  "_id": "%s",
                  "projectId": "%s",
                  "label": "Reviewed",
                  "description": "",
                  "color": "#000000",
                  "backgroundColor": "#eeeeee",
                  "criteria": []
                }, {
                  "_id": "%s",
                  "projectId": "%s",
                  "label": "Deprecated",
                  "description": "Deprecated entities",
                  "color": "#ffffff",
                  "backgroundColor": "#f0f0f0",
                  "criteria": [{
                    "match": "CompositeCriteria",
                    "matchType": "ANY",
                    "criteria": [
                      {"match": "EntityIsDeprecated"},
                      {"match": "EntityTypeIsOneOf", "types": ["Class"]}
                    ]
                  }]
                }, {
                  "_id": "%s",
                  "projectId": "%s",
                  "label": "Other",
                  "description": "",
                  "color": "#aaaaaa",
                  "backgroundColor": "#bbbbbb",
                  "criteria": [{"match": "EntityIsDeprecated"}]
                }]
                """.formatted(TAG_B, PROJECT_ID, TAG_A, PROJECT_ID, TAG_A, OTHER_PROJECT);
    }

    private static String entityTags() {
        return """
                [{
                  "projectId": "%s",
                  "entity": {"type": "ObjectProperty", "iri": "http://example.org/hasPart"},
                  "tags": ["%s"]
                }, {
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/AminoAcid"},
                  "tags": ["%s", "%s"]
                }, {
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/Other"},
                  "tags": ["%s"]
                }]
                """.formatted(PROJECT_ID, TAG_B, PROJECT_ID, TAG_A, TAG_B, OTHER_PROJECT, TAG_A);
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

    private static void assertChecksumsIncludeTags(Path projectDir) throws Exception {
        String sums = Files.readString(projectDir.resolve("SHA256SUMS"), StandardCharsets.UTF_8);
        assertThat(sums).contains("tags.jsonl").contains("entity-tags.jsonl");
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
