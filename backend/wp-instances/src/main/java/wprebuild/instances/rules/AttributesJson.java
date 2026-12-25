package wprebuild.instances.rules;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Minimal JSON-object reader for instance attribute maps (property IRI → values). */
final class AttributesJson {

    enum ValueKind {
        STRING,
        INTEGER,
        DECIMAL,
        BOOLEAN,
        NULL,
        OBJECT,
        ARRAY
    }

    record AttributeValue(ValueKind kind, String lexical) {
        AttributeValue {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(lexical, "lexical");
        }
    }

    private AttributesJson() {}

    /**
     * Parses a JSON object of data-property values. Top-level {@code null} is zero values; a scalar
     * is one value; an array is one value per element.
     */
    static Map<String, List<AttributeValue>> parseValues(String json) {
        Objects.requireNonNull(json, "json");
        Parser parser = new Parser(json);
        parser.skipWs();
        if (!parser.tryConsume('{')) {
            throw new IllegalArgumentException("attributesJson must be a JSON object");
        }
        Map<String, List<AttributeValue>> entries = new LinkedHashMap<>();
        parser.skipWs();
        if (parser.tryConsume('}')) {
            return Map.of();
        }
        while (true) {
            parser.skipWs();
            String key = parser.readString();
            parser.skipWs();
            parser.expect(':');
            parser.skipWs();
            entries.put(key, parser.readPropertyValues());
            parser.skipWs();
            if (parser.tryConsume('}')) {
                return Map.copyOf(entries);
            }
            parser.expect(',');
        }
    }

    static Map<String, List<AttributeValue>> parseValuesOrThrow(String json) {
        try {
            return parseValues(json);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("attributesJson must be a JSON object of property IRIs", e);
        }
    }

    static Map<String, ValueKind> parseObject(String json) {
        Map<String, List<AttributeValue>> values = parseValues(json);
        Map<String, ValueKind> kinds = new LinkedHashMap<>();
        values.forEach((key, list) -> kinds.put(key, summarize(list)));
        return Map.copyOf(kinds);
    }

    static Map<String, ValueKind> parseObjectOrThrow(String json) {
        try {
            return parseObject(json);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("attributesJson must be a JSON object of property IRIs", e);
        }
    }

    private static ValueKind summarize(List<AttributeValue> values) {
        if (values.isEmpty()) {
            return ValueKind.NULL;
        }
        if (values.size() == 1) {
            return values.getFirst().kind();
        }
        return ValueKind.ARRAY;
    }

    private static final class Parser {
        private final String text;
        private int index;

        Parser(String text) {
            this.text = text;
        }

        void skipWs() {
            while (index < text.length()) {
                char c = text.charAt(index);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                    index++;
                } else {
                    return;
                }
            }
        }

        boolean tryConsume(char expected) {
            if (index < text.length() && text.charAt(index) == expected) {
                index++;
                return true;
            }
            return false;
        }

        void expect(char expected) {
            if (!tryConsume(expected)) {
                throw new IllegalArgumentException("expected '" + expected + "' at index " + index);
            }
        }

        List<AttributeValue> readPropertyValues() {
            if (index >= text.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = text.charAt(index);
            if (c == 'n') {
                expectLiteral("null");
                return List.of();
            }
            if (c == '[') {
                return readArrayElements();
            }
            return List.of(readAttributeValue());
        }

        private List<AttributeValue> readArrayElements() {
            expect('[');
            skipWs();
            if (tryConsume(']')) {
                return List.of();
            }
            List<AttributeValue> elements = new ArrayList<>();
            while (true) {
                skipWs();
                elements.add(readAttributeValue());
                skipWs();
                if (tryConsume(']')) {
                    return List.copyOf(elements);
                }
                expect(',');
            }
        }

        AttributeValue readAttributeValue() {
            if (index >= text.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = text.charAt(index);
            if (c == '"') {
                return new AttributeValue(ValueKind.STRING, readString());
            }
            if (c == '{') {
                skipNested('{', '}');
                return new AttributeValue(ValueKind.OBJECT, "");
            }
            if (c == '[') {
                skipNested('[', ']');
                return new AttributeValue(ValueKind.ARRAY, "");
            }
            if (c == 't') {
                expectLiteral("true");
                return new AttributeValue(ValueKind.BOOLEAN, "true");
            }
            if (c == 'f') {
                expectLiteral("false");
                return new AttributeValue(ValueKind.BOOLEAN, "false");
            }
            if (c == 'n') {
                expectLiteral("null");
                return new AttributeValue(ValueKind.NULL, "");
            }
            if (c == '-' || (c >= '0' && c <= '9')) {
                return readNumber();
            }
            throw new IllegalArgumentException("unexpected JSON value at index " + index);
        }

        String readString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (index < text.length()) {
                char ch = text.charAt(index++);
                if (ch == '"') {
                    return sb.toString();
                }
                if (ch == '\\') {
                    if (index >= text.length()) {
                        throw new IllegalArgumentException("unterminated escape");
                    }
                    char esc = text.charAt(index++);
                    sb.append(
                            switch (esc) {
                                case '"', '\\', '/' -> esc;
                                case 'b' -> '\b';
                                case 'f' -> '\f';
                                case 'n' -> '\n';
                                case 'r' -> '\r';
                                case 't' -> '\t';
                                case 'u' -> readUnicode();
                                default -> throw new IllegalArgumentException("bad escape \\" + esc);
                            });
                } else {
                    sb.append(ch);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private char readUnicode() {
            if (index + 4 > text.length()) {
                throw new IllegalArgumentException("bad unicode escape");
            }
            int value = Integer.parseInt(text.substring(index, index + 4), 16);
            index += 4;
            return (char) value;
        }

        private AttributeValue readNumber() {
            int start = index;
            if (text.charAt(index) == '-') {
                index++;
            }
            while (index < text.length() && Character.isDigit(text.charAt(index))) {
                index++;
            }
            boolean fractional = false;
            if (index < text.length() && text.charAt(index) == '.') {
                fractional = true;
                index++;
                while (index < text.length() && Character.isDigit(text.charAt(index))) {
                    index++;
                }
            }
            if (index < text.length() && (text.charAt(index) == 'e' || text.charAt(index) == 'E')) {
                fractional = true;
                index++;
                if (index < text.length() && (text.charAt(index) == '+' || text.charAt(index) == '-')) {
                    index++;
                }
                while (index < text.length() && Character.isDigit(text.charAt(index))) {
                    index++;
                }
            }
            String number = text.substring(start, index);
            BigDecimal value = new BigDecimal(number);
            if (!fractional && value.scale() <= 0) {
                return new AttributeValue(ValueKind.INTEGER, number);
            }
            BigDecimal stripped = value.stripTrailingZeros();
            if (stripped.scale() <= 0) {
                return new AttributeValue(ValueKind.INTEGER, number);
            }
            return new AttributeValue(ValueKind.DECIMAL, number);
        }

        private void expectLiteral(String literal) {
            if (!text.startsWith(literal, index)) {
                throw new IllegalArgumentException("expected " + literal);
            }
            index += literal.length();
        }

        private void skipNested(char open, char close) {
            expect(open);
            int depth = 1;
            boolean inString = false;
            while (index < text.length() && depth > 0) {
                char ch = text.charAt(index++);
                if (inString) {
                    if (ch == '\\') {
                        index++;
                    } else if (ch == '"') {
                        inString = false;
                    }
                } else if (ch == '"') {
                    inString = true;
                } else if (ch == open) {
                    depth++;
                } else if (ch == close) {
                    depth--;
                }
            }
            if (depth != 0) {
                throw new IllegalArgumentException("unbalanced " + open + close);
            }
        }
    }
}
