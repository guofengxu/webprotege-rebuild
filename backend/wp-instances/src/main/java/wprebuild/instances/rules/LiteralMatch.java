package wprebuild.instances.rules;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Set;
import wprebuild.instances.rules.AttributesJson.AttributeValue;
import wprebuild.instances.rules.AttributesJson.ValueKind;
import wprebuild.instances.rules.EnumerationMember.MemberKind;

/** Closed-world literal equality for enumeration members (ADR-016 §5). */
final class LiteralMatch {

    private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
    private static final String RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#";
    private static final String XSD_BOOLEAN = XSD + "boolean";
    private static final Set<String> NUMERIC_DATATYPES = Set.of(
            XSD + "integer",
            XSD + "decimal",
            XSD + "int",
            XSD + "long",
            XSD + "short",
            XSD + "byte",
            XSD + "nonNegativeInteger",
            XSD + "positiveInteger",
            XSD + "nonPositiveInteger",
            XSD + "negativeInteger",
            XSD + "unsignedInt",
            XSD + "unsignedLong",
            XSD + "double",
            XSD + "float");
    private static final Set<String> STRING_DATATYPES =
            Set.of(XSD + "string", XSD + "dateTime", RDF + "PlainLiteral", RDF + "langString");

    private LiteralMatch() {}

    static boolean equalsMember(AttributeValue value, EnumerationMember member) {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(member, "member");
        if (member.kind() != MemberKind.LITERAL) {
            return false;
        }
        String datatypeIri = member.datatypeIri() == null ? "" : member.datatypeIri();
        if (value.kind() == ValueKind.STRING && isStringDatatype(datatypeIri)) {
            return value.lexical().equals(member.member());
        }
        if ((value.kind() == ValueKind.INTEGER || value.kind() == ValueKind.DECIMAL)
                && NUMERIC_DATATYPES.contains(datatypeIri)) {
            try {
                return new BigDecimal(value.lexical()).compareTo(new BigDecimal(member.member())) == 0;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        if (value.kind() == ValueKind.BOOLEAN && XSD_BOOLEAN.equals(datatypeIri)) {
            boolean jsonTrue = "true".equals(value.lexical());
            String literal = member.member();
            if (jsonTrue) {
                return "true".equals(literal) || "1".equals(literal);
            }
            return "false".equals(literal) || "0".equals(literal);
        }
        return false;
    }

    private static boolean isStringDatatype(String datatypeIri) {
        return STRING_DATATYPES.contains(datatypeIri)
                || (!NUMERIC_DATATYPES.contains(datatypeIri) && !XSD_BOOLEAN.equals(datatypeIri));
    }
}
