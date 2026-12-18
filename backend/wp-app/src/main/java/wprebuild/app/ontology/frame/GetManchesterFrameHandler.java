package wprebuild.app.ontology.frame;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.semanticweb.owlapi.model.OWLEntity;
import org.springframework.stereotype.Service;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.app.ontology.GetManchesterFrame;
import wprebuild.app.ontology.HierarchyQuery;
import wprebuild.app.ontology.ManchesterFrameResult;
import wprebuild.app.ontology.ProjectHandle;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.mansyntax.ManchesterFrameRenderer;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * Renders a Manchester Frame under the project read lock (BS-25). Permission is checked by the bus.
 *
 * <p>GateGuard facts: dispatched by CommandBus for GetManchesterFrame; Glob found
 * GetClassFrameHandler; no data files; user asked {@code 完成P7-05-manchester-frame-read-api}.
 */
@Service
public final class GetManchesterFrameHandler implements CommandHandler<GetManchesterFrame, ManchesterFrameResult> {

    private final ProjectRuntimeRegistry registry;

    private final HierarchyQuery hierarchy;

    public GetManchesterFrameHandler(ProjectRuntimeRegistry registry, HierarchyQuery hierarchy) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.hierarchy = Objects.requireNonNull(hierarchy, "hierarchy");
    }

    @Override
    public Class<GetManchesterFrame> commandType() {
        return GetManchesterFrame.class;
    }

    @Override
    public Optional<ProjectId> project(GetManchesterFrame command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(GetManchesterFrame command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public ManchesterFrameResult handle(GetManchesterFrame command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        ProjectHandle handle = registry.get(command.projectId());
        return handle.gate().read(() -> {
            ProjectRuntime runtime = handle.runtime();
            if (runtime.isCorrupted()) {
                throw new IllegalStateException("project runtime is corrupted: " + command.projectId());
            }
            OWLEntity subject = ManchesterFrames.requireSubject(runtime, command.entityType(), command.iri());
            DisplayNameView names = runtime.view(DisplayNameView.class);
            ManchesterFrameRenderer.RenderedFrame rendered =
                    new ManchesterFrameRenderer().render(runtime.ontologies(), names, subject);
            return ManchesterFrameResult.of(
                    hierarchy.nodes(runtime, List.of(subject)).getFirst(),
                    rendered.text(),
                    rendered.tooLarge(),
                    runtime.head());
        });
    }
}
