package wprebuild.app.tag;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import wprebuild.kernel.id.ProjectId;

/**
 * Resolves explicit entity tags against the project catalogue, dropping orphan ids (BS-23).
 *
 * <p>GateGuard facts: called by GetEntityTagsHandler, UpdateEntityTagsHandler, SetProjectTagsHandler;
 * Glob found WatchViews (ontology-backed); no data files; user asked {@code 完成下一个任务卡}.
 */
@Component
class TagViews {

    private final ProjectTagRepository tags;
    private final EntityTagRepository entityTags;

    TagViews(ProjectTagRepository tags, EntityTagRepository entityTags) {
        this.tags = Objects.requireNonNull(tags, "tags");
        this.entityTags = Objects.requireNonNull(entityTags, "entity tags");
    }

    EntityTagView view(ProjectId projectId, TagEntities.Target target) {
        return new EntityTagView(target.iri(), target.apiType(), explicit(projectId, target));
    }

    List<ProjectTag> explicit(ProjectId projectId, TagEntities.Target target) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(target, "target");
        return explicit(projectId, List.of(target)).getOrDefault(key(target.iri(), target.storedType()), List.of());
    }

    Map<String, List<ProjectTag>> explicit(ProjectId projectId, Collection<TagEntities.Target> targets) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(targets, "targets");
        if (targets.isEmpty()) {
            return Map.of();
        }
        Map<UUID, ProjectTag> catalogue = catalogue(projectId);
        Set<String> wanted = new LinkedHashSet<>();
        LinkedHashSet<String> iris = new LinkedHashSet<>();
        for (TagEntities.Target target : targets) {
            wanted.add(key(target.iri(), target.storedType()));
            iris.add(target.iri());
        }
        Map<String, List<ProjectTag>> grouped = new LinkedHashMap<>();
        for (EntityTag row : entityTags.listByIris(projectId, iris)) {
            String rowKey = key(row.entityIri(), row.entityType());
            if (!wanted.contains(rowKey)) {
                continue;
            }
            ProjectTag tag = catalogue.get(row.tagId());
            if (tag != null) {
                grouped.computeIfAbsent(rowKey, ignored -> new ArrayList<>()).add(tag);
            }
        }
        Map<String, List<ProjectTag>> result = new LinkedHashMap<>();
        grouped.forEach((rowKey, tags) -> result.put(rowKey, List.copyOf(tags)));
        return Map.copyOf(result);
    }

    static String key(String iri, String storedType) {
        return iri + '\0' + storedType;
    }

    private Map<UUID, ProjectTag> catalogue(ProjectId projectId) {
        Map<UUID, ProjectTag> catalogue = new LinkedHashMap<>();
        for (ProjectTag tag : tags.listByProject(projectId)) {
            catalogue.put(tag.tagId(), tag);
        }
        return catalogue;
    }
}
