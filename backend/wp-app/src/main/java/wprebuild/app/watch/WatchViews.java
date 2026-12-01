package wprebuild.app.watch;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.springframework.stereotype.Component;
import wprebuild.app.ontology.ProjectHandle;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * Resolves display names for watch API responses from the project runtime (BS-21).
 *
 * <p>GateGuard facts: called by GetEntityWatchHandler, SetEntityWatchHandler, ListMyWatchesHandler;
 * Glob found none; no data files; user asked {@code 完成下一个任务卡}.
 */
@Component
class WatchViews {

    private final ProjectRuntimeRegistry registry;

    WatchViews(ProjectRuntimeRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    EntityWatchItem item(ProjectId projectId, WatchNamedEntities.Target target, WatchType watchType) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(target, "target");
        ProjectHandle handle = registry.get(projectId);
        String displayName = handle.gate().read(() -> displayName(handle, target));
        return new EntityWatchItem(target.iri().toString(), target.apiType(), watchType, displayName);
    }

    List<EntityWatchItem> items(ProjectId projectId, List<EntityWatch> watches) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(watches, "watches");
        ProjectHandle handle = registry.get(projectId);
        return handle.gate().read(() -> {
            DisplayNameView names = names(handle);
            OWLDataFactory data = handle.runtime().ontologies().dataFactory();
            List<EntityWatchItem> result = new ArrayList<>(watches.size());
            for (EntityWatch watch : watches) {
                WatchNamedEntities.Target target = WatchNamedEntities.fromStored(watch.entityIri(), watch.entityType());
                result.add(new EntityWatchItem(
                        target.iri().toString(),
                        target.apiType(),
                        watch.watchType(),
                        names.displayName(target.toEntity(data))));
            }
            return List.copyOf(result);
        });
    }

    private static String displayName(ProjectHandle handle, WatchNamedEntities.Target target) {
        return names(handle)
                .displayName(target.toEntity(handle.runtime().ontologies().dataFactory()));
    }

    private static DisplayNameView names(ProjectHandle handle) {
        if (handle.runtime().isCorrupted()) {
            throw new IllegalStateException("project runtime is corrupted: " + handle);
        }
        return handle.runtime().view(DisplayNameView.class);
    }
}
