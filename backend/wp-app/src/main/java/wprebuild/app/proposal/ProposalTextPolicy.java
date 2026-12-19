package wprebuild.app.proposal;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Rejects control/format characters in proposal arguments and description (ADR-015).
 *
 * <p>GateGuard facts: called by {@code CreateChangeProposalHandler}, {@code ProposalTextPolicyTest};
 * Glob found none; no data files; user asked 完成任务卡 P8-05.
 */
public final class ProposalTextPolicy {

    private ProposalTextPolicy() {}

    public static boolean allows(JsonNode arguments, String description) {
        return allows(description) && allows(arguments);
    }

    public static void requireAllowed(JsonNode arguments, String description, int maxArgumentBytes, JsonMapper json) {
        String serialized = json.writeValueAsString(arguments);
        if (serialized.getBytes(StandardCharsets.UTF_8).length > maxArgumentBytes) {
            throw new IllegalArgumentException("proposal arguments exceed max-argument-bytes");
        }
        if (!allows(arguments, description)) {
            throw new IllegalArgumentException("proposal text contains disallowed characters");
        }
    }

    static boolean allows(String text) {
        if (text == null) {
            return true;
        }
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            if (!allowsCodePoint(codePoint)) {
                return false;
            }
            i += Character.charCount(codePoint);
        }
        return true;
    }

    private static boolean allows(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return true;
        }
        ArrayDeque<JsonNode> pending = new ArrayDeque<>();
        pending.add(node);
        while (!pending.isEmpty()) {
            JsonNode current = pending.removeFirst();
            if (current.isString()) {
                if (!allows(current.asString())) {
                    return false;
                }
            } else if (current.isArray() || current.isObject()) {
                for (JsonNode child : current) {
                    pending.addLast(child);
                }
            }
        }
        return true;
    }

    private static boolean allowsCodePoint(int codePoint) {
        if (codePoint == '\n' || codePoint == '\t') {
            return true;
        }
        if (codePoint == 0x2028 || codePoint == 0x2029) {
            return false;
        }
        int type = Character.getType(codePoint);
        return type != Character.CONTROL && type != Character.FORMAT;
    }
}
