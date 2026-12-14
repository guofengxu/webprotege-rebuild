package wprebuild.kernel.mansyntax;

import java.util.Objects;
import java.util.Set;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import wprebuild.kernel.iri.FreshEntityIri;

/**
 * A name the client wants created while parsing Manchester text (BS-26). The temporary IRI uses
 * discriminator {@code manchester} and has no parent.
 */
public record FreshEntityRequest(String name, EntityType<?> type) {

    private static final String DISCRIMINATOR = "manchester";

    private static final Set<EntityType<?>> SUPPORTED = Set.of(
            EntityType.CLASS,
            EntityType.OBJECT_PROPERTY,
            EntityType.DATA_PROPERTY,
            EntityType.ANNOTATION_PROPERTY,
            EntityType.NAMED_INDIVIDUAL);

    public FreshEntityRequest {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("fresh entity name must not be empty");
        }
        if (!SUPPORTED.contains(type)) {
            throw new IllegalArgumentException("fresh entity type is not supported: " + type);
        }
    }

    /** Temporary IRI for this request (BS-26). {@code langTag} is the request {@code lang}. */
    public IRI temporaryIri(String langTag) {
        return new FreshEntityIri(name, Objects.requireNonNull(langTag, "lang tag"), DISCRIMINATOR, Set.of()).toIri();
    }
}
