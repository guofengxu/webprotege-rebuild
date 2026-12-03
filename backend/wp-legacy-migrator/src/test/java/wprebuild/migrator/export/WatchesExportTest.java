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
 * Watches mongoexport → watches.jsonl (P6-90 / BS-21).
 *
 * <p>Morphia stores {@code entity} as {@code {type, iri}} ({@code EntityType.getName()}) and {@code
 * type} as {@code ENTITY}/{@code BRANCH}. Interchange flattens to {@code userId}, {@code
 * entityIri}, {@code entityType}, {@code watchType}.
 */
class WatchesExportTest {

    private static final String PROJECT_ID = "2f0b8a6e-6c1e-4c2d-9a51-0b5e0c3c1d11";
    private static final String OTHER_PROJECT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final Instant EXPORTED_AT = Instant.parse("2026-11-05T08:00:00Z");

    private final ObjectMapper json = new ObjectMapper();
    private final Clock clock = Clock.fixed(EXPORTED_AT, ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    @Test
    void exports_watches_sorted_by_user_then_entity_flattening_morphia_fields() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Watches.json"), watches(), StandardCharsets.UTF_8);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        Path projectDir = projectDir();
        List<JsonNode> lines = readJsonl(projectDir.resolve("watches.jsonl"));
        assertThat(lines).hasSize(2);

        JsonNode first = lines.get(0);
        assertThat(first.get("userId").asText()).isEqualTo("alice");
        assertThat(first.get("entityIri").asText()).isEqualTo("http://example.org/AminoAcid");
        assertThat(first.get("entityType").asText()).isEqualTo("Class");
        assertThat(first.get("watchType").asText()).isEqualTo("ENTITY");
        assertThat(first.has("projectId")).isFalse();
        assertThat(first.has("entity")).isFalse();
        assertThat(first.has("type")).isFalse();

        JsonNode second = lines.get(1);
        assertThat(second.get("userId").asText()).isEqualTo("bob");
        assertThat(second.get("entityIri").asText()).isEqualTo("http://example.org/hasPart");
        assertThat(second.get("entityType").asText()).isEqualTo("ObjectProperty");
        assertThat(second.get("watchType").asText()).isEqualTo("BRANCH");

        assertChecksumsIncludeWatches(projectDir);
        assertThat(new PackageVerifier().check(outDir())).isEmpty();

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        assertThat(report.get("warnings").toString()).doesNotContain("Watches");
    }

    @Test
    void always_writes_empty_watches_file_when_mongo_has_no_watches() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Watches.json"), "[]", StandardCharsets.UTF_8);

        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.load(mongo));

        Path projectDir = projectDir();
        assertThat(Files.readString(projectDir.resolve("watches.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertChecksumsIncludeWatches(projectDir);
    }

    @Test
    void writes_empty_watches_file_without_mongo_export_dir() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);

        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.empty());

        Path projectDir = projectDir();
        assertThat(Files.isRegularFile(projectDir.resolve("watches.jsonl"))).isTrue();
        assertThat(Files.readString(projectDir.resolve("watches.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertChecksumsIncludeWatches(projectDir);
    }

    @Test
    void missing_watches_mongoexport_warns_and_still_writes_empty_file() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        assertThat(Files.readString(projectDir().resolve("watches.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        assertThat(report.get("warnings").toString()).contains("Watches.json");
    }

    @Test
    void skips_other_projects_and_duplicate_watch_keys() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(
                mongo.resolve("Watches.json"),
                """
                [{
                  "projectId": "%s",
                  "userId": "alice",
                  "entity": {"type": "Class", "iri": "http://example.org/Other"},
                  "type": "ENTITY"
                }, {
                  "projectId": "%s",
                  "userId": "alice",
                  "entity": {"type": "Class", "iri": "http://example.org/AminoAcid"},
                  "type": "ENTITY"
                }, {
                  "projectId": "%s",
                  "userId": "alice",
                  "entity": {"type": "Class", "iri": "http://example.org/AminoAcid"},
                  "type": "BRANCH"
                }]
                """.formatted(OTHER_PROJECT, PROJECT_ID, PROJECT_ID),
                StandardCharsets.UTF_8);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        List<JsonNode> lines = readJsonl(projectDir().resolve("watches.jsonl"));
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).get("entityIri").asText()).isEqualTo("http://example.org/AminoAcid");
        assertThat(lines.get(0).get("watchType").asText()).isEqualTo("ENTITY");

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        assertThat(report.get("warnings").toString()).contains("duplicate").contains("alice");
    }

    @Test
    void package_verifier_rejects_malformed_watch_line() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("Watches.json"), "[]", StandardCharsets.UTF_8);
        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.load(mongo));

        Path projectDir = projectDir();
        Files.writeString(
                projectDir.resolve("watches.jsonl"),
                "{\"userId\":\"alice\",\"entityIri\":\"http://ex.org/A\",\"entityType\":\"Class\",\"watchType\":\"OTHER\"}\n",
                StandardCharsets.UTF_8);
        rewriteChecksums(projectDir);

        assertThat(new PackageVerifier().check(outDir()))
                .anySatisfy(failure -> assertThat(failure.rule()).isEqualTo("IC-11"));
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
    }

    private static String watches() {
        return """
                [{
                  "_id": {"$oid": "aaaaaaaaaaaaaaaaaaaaaaaa"},
                  "projectId": "%s",
                  "userId": "bob",
                  "entity": {"type": "ObjectProperty", "iri": "http://example.org/hasPart"},
                  "type": "BRANCH"
                }, {
                  "projectId": "%s",
                  "userId": "alice",
                  "entity": {"type": "Class", "iri": "http://example.org/AminoAcid"},
                  "type": "ENTITY"
                }, {
                  "projectId": "%s",
                  "userId": "carol",
                  "entity": {"type": "Class", "iri": "http://example.org/Other"},
                  "type": "ENTITY"
                }]
                """.formatted(PROJECT_ID, PROJECT_ID, OTHER_PROJECT);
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

    private static void assertChecksumsIncludeWatches(Path projectDir) throws Exception {
        String sums = Files.readString(projectDir.resolve("SHA256SUMS"), StandardCharsets.UTF_8);
        assertThat(sums).contains("watches.jsonl");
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
