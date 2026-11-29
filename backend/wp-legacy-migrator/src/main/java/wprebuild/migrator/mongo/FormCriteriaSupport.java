package wprebuild.migrator.mongo;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * First-slice form selector support (BS-17): only {@code EntityTypeIsOneOf}, {@code SubClassOf}, and
 * nesting {@code CompositeCriteria}. Any other node means the selector will not match at runtime.
 */
final class FormCriteriaSupport {

    private FormCriteriaSupport() {}

    static boolean fullySupported(JsonNode criteria) {
        if (criteria == null || !criteria.isObject()) {
            return false;
        }
        String type = criteriaType(criteria);
        if (type == null) {
            return false;
        }
        return switch (type) {
            case "EntityTypeIsOneOf", "SubClassOf" -> true;
            case "CompositeCriteria" -> {
                JsonNode children = criteria.get("criteria");
                if (children == null || !children.isArray()) {
                    yield false;
                }
                for (JsonNode child : children) {
                    if (!fullySupported(child)) {
                        yield false;
                    }
                }
                yield true;
            }
            default -> false;
        };
    }

    private static String criteriaType(JsonNode node) {
        JsonNode type = node.get("type");
        if (type != null && type.isTextual() && !type.asText().isBlank()) {
            return type.asText();
        }
        JsonNode match = node.get("match");
        if (match != null && match.isTextual() && !match.asText().isBlank()) {
            return match.asText();
        }
        return null;
    }
}
