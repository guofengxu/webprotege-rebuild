package wprebuild.app.migration;

import tools.jackson.databind.JsonNode;

/**
 * First-slice form selector support (BS-17 / P6-71): only {@code EntityTypeIsOneOf},
 * {@code SubClassOf}, and nesting {@code CompositeCriteria}. Duplicated here so migration does not
 * depend on a non-exposed ontology type.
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
        String type = text(node.get("type"));
        if (type != null) {
            return type;
        }
        return text(node.get("match"));
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode() || !node.isString()) {
            return null;
        }
        String value = node.asString();
        return value.isBlank() ? null : value;
    }
}
