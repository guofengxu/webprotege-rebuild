package wprebuild.instances.rules;

import java.util.Objects;

/**
 * One member of an enumeration axiom. {@code datatypeIri} is filled only for literals.
 */
public record EnumerationMember(MemberKind kind, String member, String datatypeIri) {

    public enum MemberKind {
        INDIVIDUAL,
        LITERAL
    }

    public EnumerationMember {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(member, "member");
        if (member.isBlank()) {
            throw new IllegalArgumentException("member must not be blank");
        }
    }
}
