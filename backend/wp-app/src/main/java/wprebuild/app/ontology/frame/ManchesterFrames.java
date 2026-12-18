package wprebuild.app.ontology.frame;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLEntity;
import wprebuild.app.ontology.EntityActions;
import wprebuild.app.ontology.FreshEntityRequestBody;
import wprebuild.app.ontology.HierarchyQuery;
import wprebuild.app.ontology.ManchesterSyntaxErrorBody;
import wprebuild.app.shared.NotFoundException;
import wprebuild.kernel.mansyntax.FreshEntityRequest;
import wprebuild.kernel.mansyntax.ManchesterSyntaxError;
import wprebuild.kernel.runtime.ProjectRuntime;

/**
 * Shared Manchester Frame read/check helpers. Request-layer checks run before kernel constructors.
 *
 * <p>GateGuard facts: called by GetManchesterFrameHandler and CheckManchesterFrameHandler; Glob
 * found ClassFrameQuery (structured frames only); no data files; user asked
 * {@code 完成P7-05-manchester-frame-read-api}.
 */
final class ManchesterFrames {

    private ManchesterFrames() {}

    static OWLEntity requireSubject(ProjectRuntime runtime, EntityType<?> type, IRI iri) {
        Objects.requireNonNull(runtime, "runtime");
        OWLEntity entity = runtime.ontologies().dataFactory().getOWLEntity(cast(type), iri);
        if (!runtime.ontologies().containsEntity(entity)) {
            throw new NotFoundException("ENTITY_NOT_FOUND", "entity not found");
        }
        return entity;
    }

    static List<FreshEntityRequest> fresh(List<FreshEntityRequestBody> bodies) {
        List<FreshEntityRequestBody> items = bodies == null ? List.of() : bodies;
        Set<String> names = new HashSet<>();
        List<FreshEntityRequest> fresh = new ArrayList<>(items.size());
        for (FreshEntityRequestBody body : items) {
            if (body == null) {
                throw new IllegalArgumentException("fresh entity is required");
            }
            if (body.name() == null || body.name().isEmpty()) {
                throw new IllegalArgumentException("fresh entity name must not be empty");
            }
            EntityType<?> type = EntityActions.parse(body.entityType());
            if (!names.add(body.name())) {
                throw new IllegalArgumentException("duplicate fresh entity name: " + body.name());
            }
            fresh.add(new FreshEntityRequest(body.name(), type));
        }
        return List.copyOf(fresh);
    }

    static ManchesterSyntaxErrorBody errorBody(
            ManchesterSyntaxError error, HierarchyQuery hierarchy, ProjectRuntime runtime) {
        return ManchesterSyntaxErrorBody.from(error, hierarchy.nodes(runtime, error.ambiguousEntities()));
    }

    @SuppressWarnings("unchecked")
    private static EntityType<OWLEntity> cast(EntityType<?> type) {
        return (EntityType<OWLEntity>) type;
    }
}
