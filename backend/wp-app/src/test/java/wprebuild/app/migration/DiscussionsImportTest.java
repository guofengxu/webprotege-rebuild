package wprebuild.app.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import wprebuild.app.discussion.DiscussionComment;
import wprebuild.app.discussion.DiscussionStatus;
import wprebuild.app.discussion.DiscussionThread;
import wprebuild.app.discussion.DiscussionThreadRepository;
import wprebuild.app.support.DatabaseTest;
import wprebuild.kernel.id.ProjectId;

/**
 * Imports {@code discussion-threads.jsonl} from a migration package (P6-81 / BS-19).
 *
 * <p>Imported HTML is always re-rendered from {@code body} via CommentRenderer; package
 * {@code renderedBody} is never trusted.
 */
@DatabaseTest
class DiscussionsImportTest {

    private static final ProjectId PROJECT = ProjectId.of("2f0b8a6e-6c1e-4c2d-9a51-0b5e0c3c1d11");

    private static final UUID THREAD_A = UUID.fromString("aaaaaaaa-1111-1111-1111-111111111111");

    private static final UUID THREAD_B = UUID.fromString("bbbbbbbb-2222-2222-2222-222222222222");

    private static final UUID COMMENT_1 = UUID.fromString("cccccccc-3333-3333-3333-333333333333");

    private static final UUID COMMENT_2 = UUID.fromString("dddddddd-4444-4444-4444-444444444444");

    private final ProjectMigrator migrator;

    private final DiscussionThreadRepository threads;

    private final JdbcClient jdbc;

    DiscussionsImportTest(ProjectMigrator migrator, DiscussionThreadRepository threads, JdbcClient jdbc) {
        this.migrator = migrator;
        this.threads = threads;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void removeSampleProject() {
        deleteProject(PROJECT);
        deleteUserIfUnreferenced("alice");
        deleteUserIfUnreferenced("bob");
    }

    @Test
    void imports_threads_re_rendering_body_and_ignoring_package_html(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeDiscussions(
                projectDir,
                threadLine(
                        THREAD_A,
                        "Class",
                        "http://example.org/AminoAcid",
                        "OPEN",
                        comment(
                                COMMENT_1,
                                "alice",
                                1_690_000_000_000L,
                                null,
                                "Safe **markdown**",
                                "<script>alert(1)</script><p>forged</p>")),
                threadLine(
                        THREAD_B,
                        "ObjectProperty",
                        "http://example.org/hasPart",
                        "CLOSED",
                        comment(
                                COMMENT_2,
                                "bob",
                                1_700_000_000_000L,
                                1_710_000_000_000L,
                                "Second note with <script>evil()</script>",
                                null)));
        appendChecksum(projectDir);

        MigrationSummary summary = migrator.importPackage(packaged, false);

        List<DiscussionThread> amino = threads.findThreadsByEntity(PROJECT, "http://example.org/AminoAcid", "Class");
        assertThat(amino).hasSize(1);
        DiscussionThread open = amino.get(0);
        assertThat(open.threadId()).isEqualTo(THREAD_A);
        assertThat(open.status()).isEqualTo(DiscussionStatus.OPEN);
        assertThat(open.comments()).hasSize(1);
        DiscussionComment first = open.comments().get(0);
        assertThat(first.commentId()).isEqualTo(COMMENT_1);
        assertThat(first.createdBy().value()).isEqualTo("alice");
        assertThat(first.createdAt()).isEqualTo(Instant.ofEpochMilli(1_690_000_000_000L));
        assertThat(first.updatedAt()).isEmpty();
        assertThat(first.body()).isEqualTo("Safe **markdown**");
        assertThat(first.renderedBody()).doesNotContain("<script>");
        assertThat(first.renderedBody()).doesNotContain("forged");
        assertThat(first.renderedBody()).contains("Safe");
        assertThat(first.renderedBody()).contains("<strong>markdown</strong>");
        assertThat(first.position()).isZero();

        List<DiscussionThread> hasPart =
                threads.findThreadsByEntity(PROJECT, "http://example.org/hasPart", "ObjectProperty");
        assertThat(hasPart).hasSize(1);
        DiscussionThread closed = hasPart.get(0);
        assertThat(closed.threadId()).isEqualTo(THREAD_B);
        assertThat(closed.status()).isEqualTo(DiscussionStatus.CLOSED);
        DiscussionComment second = closed.comments().get(0);
        assertThat(second.commentId()).isEqualTo(COMMENT_2);
        assertThat(second.createdBy().value()).isEqualTo("bob");
        assertThat(second.updatedAt()).contains(Instant.ofEpochMilli(1_710_000_000_000L));
        assertThat(second.body()).contains("<script>evil()</script>");
        assertThat(second.renderedBody()).doesNotContain("<script>");
        assertThat(second.renderedBody()).doesNotContain("evil()");

        assertThat(summary.warnings()).noneMatch(warning -> warning.contains("discussion-threads"));
    }

    @Test
    void old_package_without_discussion_file_still_succeeds() {
        MigrationSummary summary = migrator.importPackage(samplePackage(), false);

        assertThat(threads.findThreadsByEntity(PROJECT, "http://example.org/AminoAcid", "Class"))
                .isEmpty();
        assertThat(summary.warnings()).noneMatch(warning -> warning.contains("discussion-threads"));
    }

    @Test
    void empty_discussion_file_on_replace_clears_existing_threads(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeDiscussions(
                projectDir,
                threadLine(
                        THREAD_A,
                        "Class",
                        "http://example.org/AminoAcid",
                        "OPEN",
                        comment(COMMENT_1, "alice", 1_690_000_000_000L, null, "seed", null)));
        appendChecksum(projectDir);
        migrator.importPackage(packaged, false);
        assertThat(threads.findThreadsByEntity(PROJECT, "http://example.org/AminoAcid", "Class"))
                .hasSize(1);

        Files.writeString(projectDir.resolve("discussion-threads.jsonl"), "", StandardCharsets.UTF_8);
        rewriteDiscussionChecksum(projectDir);
        MigrationSummary summary = migrator.importPackage(packaged, true);

        assertThat(threads.findThreadsByEntity(PROJECT, "http://example.org/AminoAcid", "Class"))
                .isEmpty();
        assertThat(summary.warnings()).noneMatch(warning -> warning.contains("discussion-threads"));
    }

    @Test
    void imports_multi_comment_thread_with_positions(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeDiscussions(
                projectDir,
                threadLine(
                        THREAD_A,
                        "Class",
                        "http://example.org/AminoAcid",
                        "OPEN",
                        comment(COMMENT_1, "alice", 1_690_000_000_000L, null, "first", null),
                        comment(COMMENT_2, "bob", 1_700_000_000_000L, null, "second", null)));
        appendChecksum(projectDir);

        migrator.importPackage(packaged, false);

        DiscussionThread thread = threads.findThreadsByEntity(PROJECT, "http://example.org/AminoAcid", "Class")
                .get(0);
        assertThat(thread.comments()).hasSize(2);
        assertThat(thread.comments().get(0).commentId()).isEqualTo(COMMENT_1);
        assertThat(thread.comments().get(0).position()).isZero();
        assertThat(thread.comments().get(0).body()).isEqualTo("first");
        assertThat(thread.comments().get(1).commentId()).isEqualTo(COMMENT_2);
        assertThat(thread.comments().get(1).position()).isEqualTo(1);
        assertThat(thread.comments().get(1).body()).isEqualTo("second");
    }

    @Test
    void damaged_discussion_json_fails_with_ic10(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        Files.writeString(projectDir.resolve("discussion-threads.jsonl"), "{not-json\n", StandardCharsets.UTF_8);
        appendChecksum(projectDir);

        assertThatThrownBy(() -> migrator.importPackage(packaged, false))
                .isInstanceOf(InvalidMigrationPackageException.class)
                .satisfies(ex -> {
                    InvalidMigrationPackageException failure = (InvalidMigrationPackageException) ex;
                    assertThat(failure.failures())
                            .anySatisfy(item -> assertThat(item.rule()).isEqualTo("IC-10"));
                });
    }

    @Test
    void invalid_entity_type_fails_with_ic10(@TempDir Path temp) throws IOException {
        Path packaged = copyPackage(samplePackage(), temp.resolve("package"));
        Path projectDir = packaged.resolve("projects").resolve(PROJECT.toString());
        writeDiscussions(
                projectDir,
                threadLine(
                        THREAD_A,
                        "NotAnOwlType",
                        "http://example.org/AminoAcid",
                        "OPEN",
                        comment(COMMENT_1, "alice", 1_690_000_000_000L, null, "ok", null)));
        appendChecksum(projectDir);

        assertThatThrownBy(() -> migrator.importPackage(packaged, false))
                .isInstanceOf(InvalidMigrationPackageException.class)
                .satisfies(ex -> {
                    InvalidMigrationPackageException failure = (InvalidMigrationPackageException) ex;
                    assertThat(failure.failures()).anySatisfy(item -> {
                        assertThat(item.rule()).isEqualTo("IC-10");
                        assertThat(item.detail()).contains("entity.type");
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

    private static void writeDiscussions(Path projectDir, String... lines) throws IOException {
        Files.writeString(
                projectDir.resolve("discussion-threads.jsonl"),
                String.join("\n", lines) + "\n",
                StandardCharsets.UTF_8);
    }

    private static String threadLine(UUID threadId, String type, String iri, String status, String... comments) {
        return """
                {"threadId":"%s","entity":{"type":"%s","iri":"%s"},"status":"%s","comments":[%s]}
                """.formatted(threadId, type, iri, status, String.join(",", comments))
                .strip();
    }

    private static String comment(
            UUID id, String createdBy, long createdAt, Long updatedAt, String body, String renderedBody) {
        String updated = updatedAt == null ? "null" : Long.toString(updatedAt);
        String rendered = renderedBody == null ? "null" : "\"" + renderedBody.replace("\"", "\\\"") + "\"";
        String escapedBody = body.replace("\\", "\\\\").replace("\"", "\\\"");
        return """
                {"id":"%s","createdBy":"%s","createdAt":%d,"updatedAt":%s,"body":"%s","renderedBody":%s}
                """.formatted(id, createdBy, createdAt, updated, escapedBody, rendered)
                .strip();
    }

    private static void appendChecksum(Path projectDir) throws IOException {
        Path discussions = projectDir.resolve("discussion-threads.jsonl");
        Path sums = projectDir.resolve("SHA256SUMS");
        String extra = sha256(discussions) + "  discussion-threads.jsonl\n";
        Files.writeString(sums, Files.readString(sums, StandardCharsets.UTF_8) + extra, StandardCharsets.UTF_8);
    }

    /** Replaces any existing discussion-threads.jsonl checksum line after rewriting the file. */
    private static void rewriteDiscussionChecksum(Path projectDir) throws IOException {
        Path discussions = projectDir.resolve("discussion-threads.jsonl");
        Path sums = projectDir.resolve("SHA256SUMS");
        StringBuilder kept = new StringBuilder();
        for (String line : Files.readAllLines(sums, StandardCharsets.UTF_8)) {
            if (line.endsWith("  discussion-threads.jsonl")) {
                continue;
            }
            kept.append(line).append('\n');
        }
        kept.append(sha256(discussions)).append("  discussion-threads.jsonl\n");
        Files.writeString(sums, kept.toString(), StandardCharsets.UTF_8);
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
