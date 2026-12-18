package wprebuild.app.ontology.frame;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.semanticweb.owlapi.model.OWLEntity;
import org.springframework.stereotype.Service;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.app.ontology.CheckManchesterFrame;
import wprebuild.app.ontology.CheckManchesterFrameResult;
import wprebuild.app.ontology.HierarchyQuery;
import wprebuild.app.ontology.ProjectHandle;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.mansyntax.FreshEntityRequest;
import wprebuild.kernel.mansyntax.ManchesterFrameCheck;
import wprebuild.kernel.mansyntax.ManchesterFrameCheck.CheckOutcome;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * Checks Manchester text under the project read lock without writing a revision (BS-27).
 *
 * <p>GateGuard facts: dispatched by CommandBus for CheckManchesterFrame; Glob found none; no data
 * files; user asked {@code 完成P7-05-manchester-frame-read-api}.
 */
@Service
public final class CheckManchesterFrameHandler
        implements CommandHandler<CheckManchesterFrame, CheckManchesterFrameResult> {

    private final ProjectRuntimeRegistry registry;

    private final HierarchyQuery hierarchy;

    public CheckManchesterFrameHandler(ProjectRuntimeRegistry registry, HierarchyQuery hierarchy) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.hierarchy = Objects.requireNonNull(hierarchy, "hierarchy");
    }

    @Override
    public Class<CheckManchesterFrame> commandType() {
        return CheckManchesterFrame.class;
    }

    @Override
    public Optional<ProjectId> project(CheckManchesterFrame command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(CheckManchesterFrame command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.VIEW_PROJECT);
    }

    @Override
    public CheckManchesterFrameResult handle(CheckManchesterFrame command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        List<FreshEntityRequest> fresh = ManchesterFrames.fresh(command.freshEntities());
        ProjectHandle handle = registry.get(command.projectId());
        return handle.gate().read(() -> {
            ProjectRuntime runtime = handle.runtime();
            if (runtime.isCorrupted()) {
                throw new IllegalStateException("project runtime is corrupted: " + command.projectId());
            }
            OWLEntity subject = ManchesterFrames.requireSubject(runtime, command.entityType(), command.iri());
            DisplayNameView names = runtime.view(DisplayNameView.class);
            CheckOutcome outcome = new ManchesterFrameCheck()
                    .check(runtime.ontologies(), names, subject, command.to(), fresh, command.lang());
            return toResult(outcome, runtime);
        });
    }

    private CheckManchesterFrameResult toResult(CheckOutcome outcome, ProjectRuntime runtime) {
        return switch (outcome.status()) {
            case UNCHANGED -> CheckManchesterFrameResult.unchanged();
            case CHANGED -> CheckManchesterFrameResult.changed();
            case ERROR -> {
                if (outcome.error().isPresent()) {
                    yield CheckManchesterFrameResult.syntaxError(
                            ManchesterFrames.errorBody(outcome.error().orElseThrow(), hierarchy, runtime));
                }
                yield CheckManchesterFrameResult.foreignAxiom(
                        outcome.foreignAxiom().orElseThrow());
            }
        };
    }
}
