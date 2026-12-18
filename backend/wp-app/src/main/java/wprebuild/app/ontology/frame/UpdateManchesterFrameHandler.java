package wprebuild.app.ontology.frame;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.semanticweb.owlapi.model.OWLEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.app.ontology.HierarchyQuery;
import wprebuild.app.ontology.ManchesterFrameResult;
import wprebuild.app.ontology.ManchesterSyntaxProblemException;
import wprebuild.app.ontology.ProjectHandle;
import wprebuild.app.ontology.ProjectRuntimeRegistry;
import wprebuild.app.ontology.ProjectSettingsProvider;
import wprebuild.app.ontology.UpdateManchesterFrame;
import wprebuild.app.shared.ConflictException;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.mansyntax.FreshEntityRequest;
import wprebuild.kernel.mansyntax.ManchesterFrameChangeGenerator;
import wprebuild.kernel.mansyntax.ManchesterFrameChangedException;
import wprebuild.kernel.mansyntax.ManchesterFrameEdit;
import wprebuild.kernel.mansyntax.ManchesterFrameRenderer;
import wprebuild.kernel.mansyntax.ManchesterSyntaxException;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.shortform.DisplayNameView;

/**
 * Applies a Manchester Frame edit outside any read lock, then re-renders under a fresh read lock
 * (BS-27, BS-28, ADR-006).
 *
 * <p>GateGuard facts: dispatched by CommandBus for UpdateManchesterFrame; Glob found
 * UpdateClassFrameHandler and CheckManchesterFrameHandler; no data files; user asked
 * {@code 完成任务卡 P7-06-manchester-frame-save-api}.
 */
@Service
public final class UpdateManchesterFrameHandler
        implements CommandHandler<UpdateManchesterFrame, ManchesterFrameResult> {

    private static final Logger log = LoggerFactory.getLogger(UpdateManchesterFrameHandler.class);

    private final ProjectRuntimeRegistry registry;

    private final ProjectSettingsProvider settings;

    private final HierarchyQuery hierarchy;

    public UpdateManchesterFrameHandler(
            ProjectRuntimeRegistry registry, ProjectSettingsProvider settings, HierarchyQuery hierarchy) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.hierarchy = Objects.requireNonNull(hierarchy, "hierarchy");
    }

    @Override
    public Class<UpdateManchesterFrame> commandType() {
        return UpdateManchesterFrame.class;
    }

    @Override
    public Optional<ProjectId> project(UpdateManchesterFrame command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(UpdateManchesterFrame command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.EDIT_ONTOLOGY);
    }

    @Override
    public ManchesterFrameResult handle(UpdateManchesterFrame command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        List<FreshEntityRequest> fresh = ManchesterFrames.fresh(command.freshEntities());
        ProjectHandle handle = registry.get(command.projectId());
        OntologyKey target = settings.newEntitySettings(command.projectId()).targetOntology();
        OWLEntity subject = handle.gate().read(() -> {
            if (handle.runtime().isCorrupted()) {
                throw new IllegalStateException("project runtime is corrupted: " + command.projectId());
            }
            return ManchesterFrames.requireSubject(handle.runtime(), command.entityType(), command.iri());
        });
        Optional<String> message =
                command.message() == null || command.message().isEmpty()
                        ? Optional.empty()
                        : Optional.of(command.message());
        ManchesterFrameEdit edit =
                new ManchesterFrameEdit(subject, command.from(), command.to(), fresh, message, command.lang());
        try {
            // ReentrantReadWriteLock cannot upgrade a read lock: apply must run outside any read lock.
            handle.pipeline().apply(context.user(), new ManchesterFrameChangeGenerator(edit, handle.runtime(), target));
        } catch (ManchesterFrameChangedException ex) {
            throw new ConflictException(ManchesterFrameChangedException.CODE, ex.getMessage());
        } catch (ManchesterSyntaxException ex) {
            throw new ManchesterSyntaxProblemException(handle.gate().read(() -> {
                if (handle.runtime().isCorrupted()) {
                    throw new IllegalStateException("project runtime is corrupted: " + command.projectId());
                }
                return ManchesterFrames.errorBody(ex.error(), hierarchy, handle.runtime());
            }));
        }
        return handle.gate().read(() -> {
            ProjectRuntime runtime = handle.runtime();
            if (runtime.isCorrupted()) {
                throw new IllegalStateException("project runtime is corrupted: " + command.projectId());
            }
            OWLEntity stored = ManchesterFrames.requireSubject(runtime, command.entityType(), command.iri());
            DisplayNameView names = runtime.view(DisplayNameView.class);
            ManchesterFrameRenderer.RenderedFrame rendered =
                    new ManchesterFrameRenderer().render(runtime.ontologies(), names, stored);
            log.info(
                    "updated manchester frame {} in project {} at revision {}",
                    command.iri(),
                    command.projectId(),
                    runtime.head().value());
            return ManchesterFrameResult.of(
                    hierarchy.nodes(runtime, List.of(stored)).getFirst(),
                    rendered.text(),
                    rendered.tooLarge(),
                    runtime.head());
        });
    }
}
