package wprebuild.migrator.export;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** File names shared by the exporter and the verifier. */
final class PackageFiles {

    static final String MANIFEST = "manifest.json";
    static final String REVISIONS = "revisions.jsonl";
    static final String HEAD = "head.ofn-lines.gz";
    static final String FORMS = "forms.jsonl";
    static final String FORM_SELECTORS = "form-selectors.jsonl";
    static final String DISCUSSION_THREADS = "discussion-threads.jsonl";
    static final String WATCHES = "watches.jsonl";
    static final String TAGS = "tags.jsonl";
    static final String ENTITY_TAGS = "entity-tags.jsonl";
    static final String CHECKSUMS = "SHA256SUMS";
    /** Always hashed by the exporter and required by IC-1. */
    static final List<String> REQUIRED = List.of(MANIFEST, REVISIONS, HEAD);
    /** Written by the exporter; IC-1 requires them only when present (pre-P6-71 packages omit them). */
    static final List<String> FORMS_FILES = List.of(FORMS, FORM_SELECTORS);
    /**
     * Optional metadata files: IC-1 requires each in SHA256SUMS only when present on disk (pre-P6-71 /
     * pre-P6-80 / pre-P6-90 / pre-P6-98 packages may omit them).
     */
    static final List<String> OPTIONAL_CHECKED =
            List.of(FORMS, FORM_SELECTORS, DISCUSSION_THREADS, WATCHES, TAGS, ENTITY_TAGS);
    /** Exporter checksum list: required files plus forms, discussion, watch, and tag files. */
    static final List<String> CHECKED =
            List.of(MANIFEST, REVISIONS, HEAD, FORMS, FORM_SELECTORS, DISCUSSION_THREADS, WATCHES, TAGS, ENTITY_TAGS);

    private PackageFiles() {}

    static String sha256(Path file) throws IOException {
        MessageDigest digest = sha256Digest();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
