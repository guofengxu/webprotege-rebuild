package wprebuild.instances.rules;

import java.util.Objects;

/**
 * One cardinality restriction declared on a named class. {@code minCount}, {@code maxCount} and
 * {@code fillerIri} are nullable; {@code exactly n} is {@code minCount = maxCount = n}.
 */
public record ClassRestriction(
        String classIri, String propertyIri, PropertyKind kind, Integer minCount, Integer maxCount, String fillerIri) {

    public ClassRestriction {
        Objects.requireNonNull(classIri, "classIri");
        Objects.requireNonNull(propertyIri, "propertyIri");
        Objects.requireNonNull(kind, "kind");
        if (classIri.isBlank()) {
            throw new IllegalArgumentException("classIri must not be blank");
        }
        if (propertyIri.isBlank()) {
            throw new IllegalArgumentException("propertyIri must not be blank");
        }
    }
}
