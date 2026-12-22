package wprebuild.app.ontology;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLEntity;
import org.springframework.stereotype.Service;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.app.ontology.dto.EntityNode;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.ontology.ProjectOntologies;

/**
 * Reads the runtime signature and display-name view under the project read lock (P8-07).
 *
 * <p>GateGuard facts: called by {@code CommandBus} ({@code List<CommandHandler>}), Surefire
 * {@code DescribeEntitiesTest} via {@code bus.execute}; Glob found DeleteEntitiesHandler /
 * GetHierarchyRootsHandler, no DescribeEntitiesHandler; no data files; user asked 完成P8-07.
 */
@Service
public final class DescribeEntitiesHandler implements CommandHandler<DescribeEntities, List<EntityNode>> {

    private static final Comparator<OWLEntity> BY_IRI_THEN_TYPE = Comparator.comparing(
                    (OWLEntity entity) -> entity.getIRI().toString())
            .thenComparing(entity -> entity.getEntityType().getName());

    private final ProjectRuntimeRegistry registry;

    private final HierarchyQuery query;

    public DescribeEntitiesHandler(ProjectRuntimeRegistry registry, HierarchyQuery query) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.query = Objects.requireNonNull(query, "query");
    }

    @Override
    public Class<DescribeEntities> commandType() {
        return DescribeEntities.class;
    }

    @Override
    public Optional<ProjectId> project(DescribeEntities command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(DescribeEntities command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public List<EntityNode> handle(DescribeEntities command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        ProjectHandle handle = registry.get(command.projectId());
        return handle.gate().read(() -> {
            if (handle.runtime().isCorrupted()) {
                throw new IllegalStateException("project runtime is corrupted: " + command.projectId());
            }
            return query.nodes(handle.runtime(), match(handle.runtime().ontologies(), command.iris()));
        });
    }

    private static List<OWLEntity> match(ProjectOntologies ontologies, Set<IRI> iris) {
        List<OWLEntity> found = new ArrayList<>();
        ontologies.signature().filter(entity -> iris.contains(entity.getIRI())).forEach(found::add);
        found.sort(BY_IRI_THEN_TYPE);
        return List.copyOf(found);
    }
}
