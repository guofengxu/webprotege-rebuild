package wprebuild.app.tag;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import wprebuild.kernel.id.ProjectId;

/**
 * Batch lookup of explicit entity tags for the web layer (P6-95 / BS-23). Does not evaluate
 * criteria.
 *
 * <p>GateGuard facts: called by EntityNodeTagEnricher; Glob found TagViews; no data files; user
 * asked {@code 完成下一个任务卡}.
 */
@Component
public class EntityTagLookup {

    private final TagViews views;

    EntityTagLookup(TagViews views) {
        this.views = Objects.requireNonNull(views, "views");
    }

    public Map<Key, List<ProjectTag>> findExplicit(ProjectId projectId, Collection<Key> keys) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(keys, "keys");
        List<TagEntities.Target> targets = new ArrayList<>();
        for (Key key : keys) {
            if (key == null || !TagEntities.isNamedType(key.entityType())) {
                continue;
            }
            try {
                targets.add(TagEntities.parse(key.iri(), key.entityType()));
            } catch (IllegalArgumentException ignored) {
                // IRI / ontology / blank keys are not tagged (BS-23 named entities only).
            }
        }
        Map<String, List<ProjectTag>> byStored = views.explicit(projectId, targets);
        Map<Key, List<ProjectTag>> result = new LinkedHashMap<>();
        for (TagEntities.Target target : targets) {
            result.put(
                    new Key(target.iri(), target.apiType()),
                    byStored.getOrDefault(TagViews.key(target.iri(), target.storedType()), List.of()));
        }
        return Map.copyOf(result);
    }

    public record Key(String iri, String entityType) {

        public Key {
            Objects.requireNonNull(iri, "iri");
            Objects.requireNonNull(entityType, "entity type");
        }
    }
}
