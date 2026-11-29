package wprebuild.app.migration;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads {@code forms.jsonl} / {@code form-selectors.jsonl} for IC-9. Both absent → empty optional
 * (old package). Orphan selectors pass shape checks; the importer warns and skips them.
 */
final class FormsMigrationReader {

    static final String FORMS = "forms.jsonl";

    static final String FORM_SELECTORS = "form-selectors.jsonl";

    static final List<String> FORMS_FILES = List.of(FORMS, FORM_SELECTORS);

    private static final Pattern UUID_PATTERN =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private static final JsonMapper JSON = new JsonMapper();

    private FormsMigrationReader() {}

    static Optional<ImportedForms> read(Path root, Path projectDir, List<MigrationFailure> failures) {
        Path formsFile = projectDir.resolve(FORMS);
        Path selectorsFile = projectDir.resolve(FORM_SELECTORS);
        boolean formsPresent = Files.isRegularFile(formsFile) && contained(root, formsFile);
        boolean selectorsPresent = Files.isRegularFile(selectorsFile) && contained(root, selectorsFile);
        if (!formsPresent && !selectorsPresent) {
            // Pre-P6-71 packages omit both files; treat as no forms.
            return Optional.empty();
        }
        if (formsPresent != selectorsPresent) {
            failures.add(new MigrationFailure(
                    "IC-9",
                    location(projectDir, formsPresent ? FORM_SELECTORS : FORMS),
                    "forms.jsonl and form-selectors.jsonl must both be present or both absent"));
            return Optional.empty();
        }
        int before = failures.size();
        List<ImportedForm> forms = readForms(projectDir, formsFile, failures);
        List<ImportedFormSelector> selectors = readSelectors(projectDir, selectorsFile, failures);
        if (failures.size() != before) {
            return Optional.empty();
        }
        forms = forms.stream()
                .sorted(Comparator.comparingInt(ImportedForm::ordinal).thenComparing(ImportedForm::formId))
                .toList();
        return Optional.of(new ImportedForms(forms, selectors));
    }

    private static List<ImportedForm> readForms(Path projectDir, Path file, List<MigrationFailure> failures) {
        List<JsonNode> lines = readJsonlObjects(projectDir, FORMS, file, failures);
        if (lines == null) {
            return List.of();
        }
        Set<UUID> seen = new HashSet<>();
        List<ImportedForm> forms = new ArrayList<>();
        for (int index = 0; index < lines.size(); index++) {
            parseForm(projectDir, lines.get(index), index + 1, seen, forms, failures);
        }
        return forms;
    }

    private static void parseForm(
            Path projectDir,
            JsonNode line,
            int lineNumber,
            Set<UUID> seen,
            List<ImportedForm> forms,
            List<MigrationFailure> failures) {
        String where = location(projectDir, FORMS) + ":line " + lineNumber;
        UUID formId = uuid(line.get("formId"), where, failures);
        if (formId == null) {
            return;
        }
        JsonNode ordinalNode = line.get("ordinal");
        Integer ordinal = null;
        if (ordinalNode == null || !ordinalNode.isIntegralNumber() || !ordinalNode.canConvertToInt()) {
            failures.add(new MigrationFailure("IC-9", where, "ordinal must be an integer"));
        } else if (ordinalNode.intValue() < 0) {
            failures.add(new MigrationFailure("IC-9", where, "ordinal must be non-negative"));
        } else {
            ordinal = ordinalNode.intValue();
        }
        JsonNode descriptor = line.get("formDescriptor");
        String descriptorJson = null;
        if (descriptor == null || !descriptor.isObject()) {
            failures.add(new MigrationFailure("IC-9", where, "formDescriptor must be an object"));
        } else {
            String descriptorId = text(descriptor.get("formId"));
            if (descriptorId == null || !formId.toString().equals(descriptorId)) {
                failures.add(new MigrationFailure("IC-9", where, "formId must equal formDescriptor.formId"));
            } else {
                descriptorJson = descriptor.toString();
            }
        }
        if (!seen.add(formId)) {
            failures.add(new MigrationFailure("IC-9", where, "duplicate formId " + formId));
            return;
        }
        if (ordinal != null && descriptorJson != null) {
            forms.add(new ImportedForm(formId, ordinal, descriptorJson));
        }
    }

    private static List<ImportedFormSelector> readSelectors(
            Path projectDir, Path file, List<MigrationFailure> failures) {
        List<JsonNode> lines = readJsonlObjects(projectDir, FORM_SELECTORS, file, failures);
        if (lines == null) {
            return List.of();
        }
        Set<UUID> seen = new LinkedHashSet<>();
        List<ImportedFormSelector> selectors = new ArrayList<>();
        for (int index = 0; index < lines.size(); index++) {
            parseSelector(projectDir, lines.get(index), index + 1, seen, selectors, failures);
        }
        return selectors;
    }

    private static void parseSelector(
            Path projectDir,
            JsonNode line,
            int lineNumber,
            Set<UUID> seen,
            List<ImportedFormSelector> selectors,
            List<MigrationFailure> failures) {
        String where = location(projectDir, FORM_SELECTORS) + ":line " + lineNumber;
        UUID formId = uuid(line.get("formId"), where, failures);
        if (formId == null) {
            return;
        }
        JsonNode criteria = line.get("criteria");
        if (criteria == null || !criteria.isObject()) {
            failures.add(new MigrationFailure("IC-9", where, "criteria must be an object"));
            return;
        }
        // Consumer: orphan formId is a warning at import time, not an IC-9 failure.
        if (!seen.add(formId)) {
            failures.add(new MigrationFailure("IC-9", where, "duplicate formId " + formId));
            return;
        }
        selectors.add(new ImportedFormSelector(formId, criteria.toString()));
    }

    private static List<JsonNode> readJsonlObjects(
            Path projectDir, String name, Path file, List<MigrationFailure> failures) {
        String location = location(projectDir, name);
        List<JsonNode> objects = new ArrayList<>();
        boolean readable = true;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isEmpty()) {
                    continue;
                }
                try {
                    JsonNode node = JSON.readTree(line);
                    if (!node.isObject()) {
                        failures.add(
                                new MigrationFailure("IC-9", location + ":line " + lineNumber, "not a JSON object"));
                        readable = false;
                        continue;
                    }
                    objects.add(node);
                } catch (JacksonException ex) {
                    failures.add(new MigrationFailure("IC-9", location + ":line " + lineNumber, "not a JSON object"));
                    readable = false;
                }
            }
        } catch (IOException ex) {
            failures.add(new MigrationFailure("IC-9", location, "cannot read file"));
            return null;
        }
        return readable ? objects : null;
    }

    private static UUID uuid(JsonNode node, String where, List<MigrationFailure> failures) {
        String value = text(node);
        if (value == null || !UUID_PATTERN.matcher(value).matches()) {
            failures.add(new MigrationFailure("IC-9", where, "formId must be a UUID"));
            return null;
        }
        return UUID.fromString(value);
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

    private static String location(Path projectDir, String name) {
        return "projects/" + projectDir.getFileName() + "/" + name;
    }
}
