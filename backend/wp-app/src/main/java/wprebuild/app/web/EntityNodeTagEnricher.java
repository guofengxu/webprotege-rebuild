package wprebuild.app.web;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import wprebuild.app.ontology.dto.EntityNode;
import wprebuild.app.ontology.dto.EntityTagSummary;
import wprebuild.app.tag.EntityTagLookup;
import wprebuild.app.tag.ProjectTag;
import wprebuild.kernel.id.ProjectId;

/**
 * Fills {@link EntityNode#tags()} after hierarchy and search commands. Ontology and search handlers
 * do not depend on {@code tag} (P6-95 / BS-23).
 *
 * <p>GateGuard facts: called by ProjectController; Glob found TagController; no data files; user
 * asked {@code 完成下一个任务卡}.
 */
@Component
public class EntityNodeTagEnricher {

    private final EntityTagLookup lookup;

    public EntityNodeTagEnricher(EntityTagLookup lookup) {
        this.lookup = Objects.requireNonNull(lookup, "lookup");
    }

    public List<EntityNode> enrich(ProjectId projectId, List<EntityNode> nodes) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(nodes, "nodes");
        if (nodes.isEmpty()) {
            return nodes;
        }
        return rewrite(nodes, load(projectId, nodes));
    }

    public List<List<EntityNode>> enrichPaths(ProjectId projectId, List<List<EntityNode>> paths) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(paths, "paths");
        if (paths.isEmpty()) {
            return paths;
        }
        List<EntityNode> flat = new ArrayList<>();
        for (List<EntityNode> path : paths) {
            flat.addAll(path);
        }
        Map<EntityTagLookup.Key, List<EntityTagSummary>> loaded = load(projectId, flat);
        List<List<EntityNode>> result = new ArrayList<>(paths.size());
        for (List<EntityNode> path : paths) {
            result.add(rewrite(path, loaded));
        }
        return List.copyOf(result);
    }

    private Map<EntityTagLookup.Key, List<EntityTagSummary>> load(ProjectId projectId, List<EntityNode> nodes) {
        LinkedHashSet<EntityTagLookup.Key> keys = new LinkedHashSet<>();
        for (EntityNode node : nodes) {
            keys.add(new EntityTagLookup.Key(node.iri(), node.entityType()));
        }
        Map<EntityTagLookup.Key, List<ProjectTag>> found = lookup.findExplicit(projectId, keys);
        Map<EntityTagLookup.Key, List<EntityTagSummary>> summaries = new LinkedHashMap<>();
        found.forEach((key, tags) ->
                summaries.put(key, tags.stream().map(this::summary).toList()));
        return summaries;
    }

    private static List<EntityNode> rewrite(
            List<EntityNode> nodes, Map<EntityTagLookup.Key, List<EntityTagSummary>> loaded) {
        List<EntityNode> result = new ArrayList<>(nodes.size());
        for (EntityNode node : nodes) {
            List<EntityTagSummary> tags =
                    loaded.getOrDefault(new EntityTagLookup.Key(node.iri(), node.entityType()), List.of());
            result.add(node.withTags(tags));
        }
        return List.copyOf(result);
    }

    private EntityTagSummary summary(ProjectTag tag) {
        return new EntityTagSummary(tag.tagId(), tag.label(), tag.color(), tag.backgroundColor());
    }
}
