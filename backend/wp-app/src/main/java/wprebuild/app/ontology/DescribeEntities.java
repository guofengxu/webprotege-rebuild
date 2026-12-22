package wprebuild.app.ontology;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.semanticweb.owlapi.model.IRI;
import wprebuild.app.bus.Command;
import wprebuild.app.ontology.dto.EntityNode;
import wprebuild.kernel.id.ProjectId;

/**
 * Looks up entities that currently exist for the given IRIs (P8-07). Requires {@code VIEW_PROJECT}.
 * Missing IRIs are omitted. The same IRI with several entity types yields one node per type.
 *
 * <p>GateGuard facts: called by {@code DescribeEntitiesHandler}, {@code ProposalTools}, Surefire
 * {@code DescribeEntitiesTest} / {@code McpProposeDeleteToolTest} (tasks/P8/P8-07-propose-delete-tool.md
 * line 49); Glob found GetHierarchyRoots / DeleteEntities, no DescribeEntities; no data files; user
 * asked 完成P8-07.
 */
public record DescribeEntities(ProjectId projectId, Set<IRI> iris) implements Command<List<EntityNode>> {

    public static final int MAX_IRIS = 100;

    public DescribeEntities {
        Objects.requireNonNull(projectId, "project id");
        iris = Set.copyOf(Objects.requireNonNull(iris, "iris"));
        if (iris.isEmpty()) {
            throw new IllegalArgumentException("iris must not be empty");
        }
        if (iris.size() > MAX_IRIS) {
            throw new IllegalArgumentException("iris must contain at most " + MAX_IRIS + " entries");
        }
    }
}
