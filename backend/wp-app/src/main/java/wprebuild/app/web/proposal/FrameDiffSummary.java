package wprebuild.app.web.proposal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.semanticweb.owlapi.vocab.OWLRDFVocabulary;
import tools.jackson.databind.JsonNode;

/**
 * Plain-text field-count summary of a frame update. Names are quoted and truncated; the body never
 * includes raw JSON (ADR-015). Compares JSON so this module does not name {@code ontology.frame}
 * types, which are not a named interface.
 *
 * <p>GateGuard facts: called by {@code UpdateFrameExecutor.summary}, {@code ProposalTools}, and
 * Surefire {@code FrameDiffSummaryTest} (tasks/P8/P8-06-propose-frame-tool.md line 27); Glob found
 * none; no data files; user asked 完成P8-06-propose-frame-tool.
 */
public final class FrameDiffSummary {

    static final int NAME_LIMIT = 60;

    private static final String LABEL = OWLRDFVocabulary.RDFS_LABEL.getIRI().toString();

    private FrameDiffSummary() {}

    public static String of(String entityType, JsonNode from, JsonNode to) {
        Objects.requireNonNull(entityType, "entity type");
        JsonNode before = requireObject(from, "from");
        JsonNode after = requireObject(to, "to");
        return switch (entityType) {
            case "class" -> ofClass(before, after);
            case "object-property" -> ofObject(before, after);
            case "data-property" -> ofData(before, after);
            case "annotation-property" -> ofAnnotation(before, after);
            case "named-individual" -> ofIndividual(before, after);
            default -> throw new IllegalArgumentException("unsupported entity type: " + entityType);
        };
    }

    private static String ofClass(JsonNode from, JsonNode to) {
        List<String> parts = new ArrayList<>();
        add(parts, entities(from, to, "parents"), "父类");
        add(parts, annotations(from, to), "注解");
        add(parts, labels(from, to), "标签");
        add(parts, propertyValues(from, to), "属性值");
        add(parts, strings(from, to, "otherAxioms"), "其它公理");
        return header("类", to, parts);
    }

    private static String ofObject(JsonNode from, JsonNode to) {
        List<String> parts = new ArrayList<>();
        add(parts, entities(from, to, "parents"), "父属性");
        add(parts, annotations(from, to), "注解");
        add(parts, labels(from, to), "标签");
        add(parts, entities(from, to, "domains"), "定义域");
        add(parts, entities(from, to, "ranges"), "值域");
        add(parts, strings(from, to, "characteristics"), "特性");
        add(parts, entities(from, to, "inverses"), "逆属性");
        add(parts, strings(from, to, "otherAxioms"), "其它公理");
        return header("对象属性", to, parts);
    }

    private static String ofData(JsonNode from, JsonNode to) {
        List<String> parts = new ArrayList<>();
        add(parts, entities(from, to, "parents"), "父属性");
        add(parts, annotations(from, to), "注解");
        add(parts, labels(from, to), "标签");
        add(parts, entities(from, to, "domains"), "定义域");
        add(parts, entities(from, to, "ranges"), "值域");
        add(parts, flag(from, to, "functional"), "函数性");
        add(parts, strings(from, to, "otherAxioms"), "其它公理");
        return header("数据属性", to, parts);
    }

    private static String ofAnnotation(JsonNode from, JsonNode to) {
        List<String> parts = new ArrayList<>();
        add(parts, entities(from, to, "parents"), "父属性");
        add(parts, annotations(from, to), "注解");
        add(parts, labels(from, to), "标签");
        add(parts, strings(from, to, "domains"), "定义域");
        add(parts, strings(from, to, "ranges"), "值域");
        add(parts, strings(from, to, "otherAxioms"), "其它公理");
        return header("注解属性", to, parts);
    }

    private static String ofIndividual(JsonNode from, JsonNode to) {
        List<String> parts = new ArrayList<>();
        add(parts, annotations(from, to), "注解");
        add(parts, labels(from, to), "标签");
        add(parts, entities(from, to, "types"), "类型");
        add(parts, objectAssertions(from, to), "对象属性断言");
        add(parts, dataAssertions(from, to), "数据属性断言");
        add(parts, entities(from, to, "sameIndividuals"), "相同个体");
        add(parts, strings(from, to, "otherAxioms"), "其它公理");
        return header("个体", to, parts);
    }

    private static String header(String kind, JsonNode frame, List<String> parts) {
        JsonNode subject = frame.path("subject");
        String changes = parts.isEmpty() ? "无字段变化" : String.join("，", parts);
        return "修改" + kind + quoted(text(subject, "displayName")) + "（" + clip(text(subject, "iri")) + "）：" + changes;
    }

    private static void add(List<String> parts, Counts counts, String noun) {
        if (counts.added() > 0) {
            parts.add("新增" + noun + " " + counts.added() + " 个");
        }
        if (counts.removed() > 0) {
            parts.add("删除" + noun + " " + counts.removed() + " 个");
        }
        if (counts.changed() > 0) {
            parts.add("修改" + noun + " " + counts.changed() + " 个");
        }
    }

    private static Counts entities(JsonNode from, JsonNode to, String field) {
        return diff(items(from, field), items(to, field), node -> text(node, "iri"));
    }

    private static Counts strings(JsonNode from, JsonNode to, String field) {
        return diff(items(from, field), items(to, field), FrameDiffSummary::textOf);
    }

    private static Counts labels(JsonNode from, JsonNode to) {
        return diff(labelsOf(from), labelsOf(to), FrameDiffSummary::lang);
    }

    private static Counts annotations(JsonNode from, JsonNode to) {
        return diff(nonLabels(from), nonLabels(to), FrameDiffSummary::annotationKey);
    }

    private static Counts propertyValues(JsonNode from, JsonNode to) {
        return diff(
                items(from, "propertyValues"),
                items(to, "propertyValues"),
                node -> text(node.path("property"), "iri") + "\0" + text(node, "kind") + "\0"
                        + valueKey(node.get("filler")));
    }

    private static Counts objectAssertions(JsonNode from, JsonNode to) {
        return diff(
                items(from, "objectPropertyAssertions"),
                items(to, "objectPropertyAssertions"),
                node -> text(node.path("property"), "iri") + "\0" + text(node.path("individual"), "iri"));
    }

    private static Counts dataAssertions(JsonNode from, JsonNode to) {
        return diff(
                items(from, "dataPropertyAssertions"),
                items(to, "dataPropertyAssertions"),
                node -> text(node.path("property"), "iri") + "\0" + valueKey(node.get("value")));
    }

    private static Counts flag(JsonNode from, JsonNode to, String field) {
        return from.path(field).asBoolean() == to.path(field).asBoolean() ? Counts.NONE : new Counts(0, 0, 1);
    }

    private static Counts diff(List<JsonNode> from, List<JsonNode> to, Function<JsonNode, String> key) {
        Map<String, List<JsonNode>> before = group(from, key);
        Map<String, List<JsonNode>> after = group(to, key);
        int added = 0;
        int removed = 0;
        int changed = 0;
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        keys.addAll(before.keySet());
        keys.addAll(after.keySet());
        for (String item : keys) {
            Counts part = slot(before.getOrDefault(item, List.of()), after.getOrDefault(item, List.of()));
            added += part.added();
            removed += part.removed();
            changed += part.changed();
        }
        return new Counts(added, removed, changed);
    }

    private static Counts slot(List<JsonNode> from, List<JsonNode> to) {
        Map<JsonNode, Integer> before = frequencies(from);
        Map<JsonNode, Integer> after = frequencies(to);
        int matched = 0;
        for (Map.Entry<JsonNode, Integer> entry : before.entrySet()) {
            matched += Math.min(entry.getValue(), after.getOrDefault(entry.getKey(), 0));
        }
        int leftoverFrom = from.size() - matched;
        int leftoverTo = to.size() - matched;
        int changed = Math.min(leftoverFrom, leftoverTo);
        return new Counts(leftoverTo - changed, leftoverFrom - changed, changed);
    }

    private static Map<String, List<JsonNode>> group(List<JsonNode> values, Function<JsonNode, String> key) {
        Map<String, List<JsonNode>> grouped = new LinkedHashMap<>();
        for (JsonNode value : values) {
            grouped.computeIfAbsent(key.apply(value), ignored -> new ArrayList<>())
                    .add(value);
        }
        return grouped;
    }

    private static Map<JsonNode, Integer> frequencies(List<JsonNode> values) {
        Map<JsonNode, Integer> counted = new LinkedHashMap<>();
        for (JsonNode value : values) {
            counted.merge(value, 1, Integer::sum);
        }
        return counted;
    }

    private static List<JsonNode> labelsOf(JsonNode frame) {
        return items(frame, "annotations").stream()
                .filter(FrameDiffSummary::isLabel)
                .toList();
    }

    private static List<JsonNode> nonLabels(JsonNode frame) {
        return items(frame, "annotations").stream()
                .filter(value -> !isLabel(value))
                .toList();
    }

    private static boolean isLabel(JsonNode value) {
        return LABEL.equals(text(value.path("property"), "iri"));
    }

    private static String annotationKey(JsonNode value) {
        return text(value.path("property"), "iri") + "\0" + lang(value);
    }

    private static String valueKey(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return "";
        }
        return switch (text(value, "type")) {
            case "iri" -> text(value.path("entity"), "iri");
            case "literal" -> text(value, "lexical") + "\0" + text(value, "datatype") + "\0" + lang(value);
            default -> textOf(value);
        };
    }

    private static List<JsonNode> items(JsonNode parent, String field) {
        JsonNode node = parent.get(field);
        if (node == null || node.isNull() || node.isMissingNode() || !node.isArray()) {
            return List.of();
        }
        List<JsonNode> values = new ArrayList<>();
        node.forEach(values::add);
        return values;
    }

    private static JsonNode requireObject(JsonNode node, String field) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            throw new IllegalArgumentException(field + " is required");
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException(field + " must be an object");
        }
        return node;
    }

    private static String lang(JsonNode node) {
        return text(node, "lang");
    }

    private static String text(JsonNode node, String field) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "";
        }
        return textOf(node.get(field));
    }

    private static String textOf(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "";
        }
        String value = node.asString();
        return value == null ? "" : value;
    }

    private static String quoted(String raw) {
        return "「" + clip(raw) + "」";
    }

    private static String clip(String raw) {
        String text = display(raw);
        if (text.length() > NAME_LIMIT) {
            return text.substring(0, NAME_LIMIT);
        }
        return text;
    }

    private static String display(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            out.append(
                    switch (c) {
                        case '\r', '\n', '\t', '「', '」', '（', '）', '：', '"', '(', ')' -> ' ';
                        default -> c;
                    });
        }
        return out.toString();
    }

    private record Counts(int added, int removed, int changed) {
        static final Counts NONE = new Counts(0, 0, 0);
    }
}
