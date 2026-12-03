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
 * EntityDiscussionThreads mongoexport → discussion-threads.jsonl (P6-80 / BS-19).
 *
 * <p>Morphia stores thread {@code _id} and comment {@code _id}; interchange uses {@code threadId}
 * and {@code comments[].id}. {@code entity} keeps Morphia's {@code {type, iri}} shape
 * ({@code EntityType.getName()}).
 */
class DiscussionsExportTest {

    private static final String PROJECT_ID = "2f0b8a6e-6c1e-4c2d-9a51-0b5e0c3c1d11";
    private static final String OTHER_PROJECT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String THREAD_A = "aaaaaaaa-1111-1111-1111-111111111111";
    private static final String THREAD_B = "bbbbbbbb-2222-2222-2222-222222222222";
    private static final String COMMENT_1 = "cccccccc-3333-3333-3333-333333333333";
    private static final String COMMENT_2 = "dddddddd-4444-4444-4444-444444444444";
    private static final Instant EXPORTED_AT = Instant.parse("2026-11-05T08:00:00Z");

    private final ObjectMapper json = new ObjectMapper();
    private final Clock clock = Clock.fixed(EXPORTED_AT, ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    @Test
    void exports_threads_sorted_by_thread_id_preserving_body_and_rendered_body() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("EntityDiscussionThreads.json"), threads(), StandardCharsets.UTF_8);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        Path projectDir = projectDir();
        List<JsonNode> lines = readJsonl(projectDir.resolve("discussion-threads.jsonl"));
        assertThat(lines).hasSize(2);

        JsonNode first = lines.get(0);
        assertThat(first.get("threadId").asText()).isEqualTo(THREAD_A);
        assertThat(first.get("status").asText()).isEqualTo("CLOSED");
        assertThat(first.get("entity").get("type").asText()).isEqualTo("Class");
        assertThat(first.get("entity").get("iri").asText()).isEqualTo("http://example.org/AminoAcid");
        assertThat(first.has("projectId")).isFalse();
        JsonNode comments = first.get("comments");
        assertThat(comments).hasSize(1);
        assertThat(comments.get(0).get("id").asText()).isEqualTo(COMMENT_1);
        assertThat(comments.get(0).get("createdBy").asText()).isEqualTo("alice");
        assertThat(comments.get(0).get("createdAt").asLong()).isEqualTo(1_690_000_000_000L);
        assertThat(comments.get(0).get("updatedAt").isNull()).isTrue();
        assertThat(comments.get(0).get("body").asText()).isEqualTo("First **comment**");
        assertThat(comments.get(0).get("renderedBody").asText()).isEqualTo("<p>First <strong>comment</strong></p>");

        JsonNode second = lines.get(1);
        assertThat(second.get("threadId").asText()).isEqualTo(THREAD_B);
        assertThat(second.get("status").asText()).isEqualTo("OPEN");
        assertThat(second.get("entity").get("type").asText()).isEqualTo("ObjectProperty");
        assertThat(second.get("entity").get("iri").asText()).isEqualTo("http://example.org/hasPart");
        assertThat(second.get("comments")).hasSize(1);
        assertThat(second.get("comments").get(0).get("id").asText()).isEqualTo(COMMENT_2);
        assertThat(second.get("comments").get(0).get("updatedAt").asLong()).isEqualTo(1_700_000_000_000L);
        assertThat(second.get("comments").get(0).get("renderedBody").isNull()).isTrue();

        assertChecksumsIncludeDiscussions(projectDir);

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        JsonNode project = report.get("projects").get(0);
        assertThat(project.get("discussionThreadCount").intValue()).isEqualTo(2);
        assertThat(report.get("warnings").toString()).doesNotContain("EntityDiscussionThreads");
        assertThat(new PackageVerifier().check(outDir())).isEmpty();
    }

    @Test
    void always_writes_empty_discussion_file_when_mongo_has_no_threads() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("EntityDiscussionThreads.json"), "[]", StandardCharsets.UTF_8);

        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.load(mongo));

        Path projectDir = projectDir();
        assertThat(Files.readString(projectDir.resolve("discussion-threads.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertChecksumsIncludeDiscussions(projectDir);

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        assertThat(report.get("projects").get(0).get("discussionThreadCount").intValue())
                .isZero();
    }

    @Test
    void writes_empty_discussion_file_without_mongo_export_dir() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);

        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.empty());

        Path projectDir = projectDir();
        assertThat(Files.isRegularFile(projectDir.resolve("discussion-threads.jsonl")))
                .isTrue();
        assertThat(Files.readString(projectDir.resolve("discussion-threads.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        assertChecksumsIncludeDiscussions(projectDir);

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        assertThat(report.get("projects").get(0).get("discussionThreadCount").intValue())
                .isZero();
    }

    @Test
    void missing_discussion_mongoexport_warns_and_still_writes_empty_file() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        assertThat(Files.readString(projectDir().resolve("discussion-threads.jsonl"), StandardCharsets.UTF_8))
                .isEmpty();
        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        assertThat(report.get("warnings").toString()).contains("EntityDiscussionThreads.json");
    }

    @Test
    void skips_other_projects_and_duplicate_thread_ids() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(
                mongo.resolve("EntityDiscussionThreads.json"),
                """
                [{
                  "_id": "%s",
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/Other"},
                  "status": "OPEN",
                  "comments": []
                }, {
                  "_id": "%s",
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/First"},
                  "status": "OPEN",
                  "comments": []
                }, {
                  "_id": "%s",
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/Dup"},
                  "status": "CLOSED",
                  "comments": []
                }]
                """.formatted(THREAD_A, OTHER_PROJECT, THREAD_A, PROJECT_ID, THREAD_A, PROJECT_ID),
                StandardCharsets.UTF_8);

        MongoMetadata metadata = MongoMetadata.load(mongo);
        new ProjectExporter(clock).export(dataDir, outDir(), metadata);

        List<JsonNode> lines = readJsonl(projectDir().resolve("discussion-threads.jsonl"));
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).get("entity").get("iri").asText()).isEqualTo("http://example.org/First");

        JsonNode report = json.readTree(Files.readString(outDir().resolve("migration-report.json")));
        assertThat(report.get("projects").get(0).get("discussionThreadCount").intValue())
                .isEqualTo(1);
        assertThat(report.get("warnings").toString()).contains(THREAD_A).contains("duplicate");
    }

    @Test
    void package_verifier_rejects_malformed_discussion_line() throws Exception {
        Path dataDir = emptyProject(PROJECT_ID);
        Path mongo = mongoDir();
        writeMinimalMongo(mongo);
        Files.writeString(mongo.resolve("EntityDiscussionThreads.json"), "[]", StandardCharsets.UTF_8);
        new ProjectExporter(clock).export(dataDir, outDir(), MongoMetadata.load(mongo));

        Path projectDir = projectDir();
        Files.writeString(
                projectDir.resolve("discussion-threads.jsonl"),
                "{\"threadId\":\"not-a-uuid\",\"entity\":{\"type\":\"Class\",\"iri\":\"http://ex.org/A\"},\"status\":\"OPEN\",\"comments\":[]}\n",
                StandardCharsets.UTF_8);
        rewriteChecksums(projectDir);

        assertThat(new PackageVerifier().check(outDir()))
                .anySatisfy(failure -> assertThat(failure.rule()).isEqualTo("IC-10"));
    }

    private void writeMinimalMongo(Path mongo) throws Exception {
        Files.writeString(mongo.resolve("ProjectDetails.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("Users.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("RoleAssignments.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("PrefixDeclarations.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("EntityCrudKitSettings.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("Forms.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(mongo.resolve("FormSelectors.json"), "[]", StandardCharsets.UTF_8);
    }

    private static String threads() {
        return """
                [{
                  "_id": "%s",
                  "projectId": "%s",
                  "entity": {"type": "ObjectProperty", "iri": "http://example.org/hasPart"},
                  "status": "OPEN",
                  "comments": [{
                    "_id": "%s",
                    "createdBy": "bob",
                    "createdAt": {"$numberLong": "1695000000000"},
                    "updatedAt": {"$numberLong": "1700000000000"},
                    "body": "Property note",
                    "renderedBody": null
                  }]
                }, {
                  "_id": "%s",
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/AminoAcid"},
                  "status": "CLOSED",
                  "comments": [{
                    "_id": "%s",
                    "createdBy": "alice",
                    "createdAt": 1690000000000,
                    "body": "First **comment**",
                    "renderedBody": "<p>First <strong>comment</strong></p>"
                  }]
                }, {
                  "_id": "eeeeeeee-5555-5555-5555-555555555555",
                  "projectId": "%s",
                  "entity": {"type": "Class", "iri": "http://example.org/Other"},
                  "status": "OPEN",
                  "comments": []
                }]
                """.formatted(THREAD_B, PROJECT_ID, COMMENT_2, THREAD_A, PROJECT_ID, COMMENT_1, OTHER_PROJECT);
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

    private static void assertChecksumsIncludeDiscussions(Path projectDir) throws Exception {
        String sums = Files.readString(projectDir.resolve("SHA256SUMS"), StandardCharsets.UTF_8);
        assertThat(sums).contains("discussion-threads.jsonl");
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
