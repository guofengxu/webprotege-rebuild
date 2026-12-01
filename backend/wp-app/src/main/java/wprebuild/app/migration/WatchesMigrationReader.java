package wprebuild.app.migration;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.semanticweb.owlapi.model.IRI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.watch.WatchType;

/**
 * Reads {@code watches.jsonl}. Absent → empty optional (old package). Invalid rows become
 * warnings; the file never fails IC-11 on the consumer (P6-91).
 */
final class WatchesMigrationReader {

    static final String WATCHES = "watches.jsonl";

    private static final Logger log = LoggerFactory.getLogger(WatchesMigrationReader.class);

    private static final Set<String> ENTITY_TYPES =
            Set.of("Class", "ObjectProperty", "DataProperty", "AnnotationProperty", "NamedIndividual", "Datatype");

    private static final JsonMapper JSON = new JsonMapper();

    private WatchesMigrationReader() {}

    static Optional<ImportedWatches> read(Path root, Path projectDir) {
        Path file = projectDir.resolve(WATCHES);
        if (!Files.isRegularFile(file) || !contained(root, file)) {
            return Optional.empty();
        }
        List<ImportedWatch> watches = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isEmpty()) {
                    continue;
                }
                parseLine(projectDir, line, lineNumber, watches, skipped);
            }
        } catch (IOException ex) {
            log.warn("cannot read {}", location(projectDir), ex);
            skipped.add(location(projectDir) + ": cannot read file");
        }
        return Optional.of(new ImportedWatches(List.copyOf(watches), List.copyOf(skipped)));
    }

    private static void parseLine(
            Path projectDir, String line, int lineNumber, List<ImportedWatch> watches, List<String> skipped) {
        String where = location(projectDir) + ":line " + lineNumber;
        JsonNode node;
        try {
            node = JSON.readTree(line);
        } catch (JacksonException ex) {
            skipped.add(where + ": not a JSON object");
            return;
        }
        if (!node.isObject()) {
            skipped.add(where + ": not a JSON object");
            return;
        }
        String userId = text(node.get("userId"));
        if (userId == null) {
            skipped.add(where + ": userId must be a non-blank string");
            return;
        }
        String entityIri = text(node.get("entityIri"));
        if (entityIri == null) {
            skipped.add(where + ": entityIri must be a non-blank string");
            return;
        }
        entityIri = entityIri.strip();
        if (entityIri.startsWith("_:")) {
            skipped.add(where + ": anonymous individuals cannot be watched");
            return;
        }
        try {
            IRI iri = IRI.create(entityIri);
            if (!iri.isAbsolute()) {
                skipped.add(where + ": entityIri is not an absolute IRI");
                return;
            }
        } catch (RuntimeException ex) {
            skipped.add(where + ": entityIri is not an absolute IRI");
            return;
        }
        String entityType = text(node.get("entityType"));
        if (entityType == null || !ENTITY_TYPES.contains(entityType)) {
            skipped.add(where + ": entityType must be an OWL EntityType.getName() value");
            return;
        }
        String watchTypeText = text(node.get("watchType"));
        WatchType watchType = parseWatchType(watchTypeText);
        if (watchType == null) {
            skipped.add(where + ": watchType must be ENTITY or BRANCH");
            return;
        }
        watches.add(new ImportedWatch(userId, entityIri, entityType, watchType));
    }

    private static WatchType parseWatchType(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return WatchType.valueOf(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode() || !node.isString()) {
            return null;
        }
        String value = node.asString();
        return value.isBlank() ? null : value;
    }

    private static boolean contained(Path root, Path file) {
        try {
            return file.toRealPath().startsWith(root.toRealPath());
        } catch (IOException ex) {
            return false;
        }
    }

    private static String location(Path projectDir) {
        return "projects/" + projectDir.getFileName() + "/" + WATCHES;
    }
}
