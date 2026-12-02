package wprebuild.app.tag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
        Map<UUID, ProjectTag> catalogue = catalogue(projectId);
        List<ProjectTag> result = new ArrayList<>();
        for (EntityTag row : entityTags.listByEntity(projectId, target.iri(), target.storedType())) {
            ProjectTag tag = catalogue.get(row.tagId());
            if (tag != null) {
                result.add(tag);
            }
        }
        return List.copyOf(result);
    }

    private Map<UUID, ProjectTag> catalogue(ProjectId projectId) {
        Map<UUID, ProjectTag> catalogue = new LinkedHashMap<>();
        for (ProjectTag tag : tags.listByProject(projectId)) {
            catalogue.put(tag.tagId(), tag);
        }
        return catalogue;
    }
}
