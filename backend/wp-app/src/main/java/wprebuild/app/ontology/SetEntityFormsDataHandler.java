package wprebuild.app.ontology;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import wprebuild.app.access.Action;
import wprebuild.app.bus.CommandContext;
import wprebuild.app.bus.CommandHandler;
import wprebuild.app.ontology.form.EntityFormDataMapper;
import wprebuild.app.shared.ConflictException;
import wprebuild.app.shared.NotFoundException;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.form.EntityFormChangeListGenerator;
import wprebuild.kernel.form.FormData;
import wprebuild.kernel.form.FormDataChangedException;
import wprebuild.kernel.form.FormId;
import wprebuild.kernel.form.UnsupportedFormControlEditException;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.revision.Revision;
import wprebuild.kernel.runtime.ChangeApplicationResult;
import wprebuild.kernel.runtime.ProjectRuntime;
import wprebuild.kernel.runtime.StaleHeadException;

/**
 * Applies entity form edits via {@link EntityFormChangeListGenerator} and expectedHead (BS-18).
 *
 * <p>GateGuard facts: called by CommandBus from {@code EntityFormsController}; Glob found none
 * besides the new test; no data files; user asked {@code 完成 P6-73 任务卡}.
 */
@Service
public final class SetEntityFormsDataHandler implements CommandHandler<SetEntityFormsData, SetEntityFormsData.Result> {

    public static final String STALE_HEAD = "STALE_HEAD";

    private static final Logger log = LoggerFactory.getLogger(SetEntityFormsDataHandler.class);

    private static final List<EntityType<?>> LOOKUP_TYPES = List.of(
            EntityType.CLASS,
            EntityType.OBJECT_PROPERTY,
            EntityType.DATA_PROPERTY,
            EntityType.ANNOTATION_PROPERTY,
            EntityType.NAMED_INDIVIDUAL,
            EntityType.DATATYPE);

    private final ProjectRuntimeRegistry registry;
    private final ProjectSettingsProvider settings;
    private final EntityFormDataMapper mapper;

    public SetEntityFormsDataHandler(
            ProjectRuntimeRegistry registry, ProjectSettingsProvider settings, EntityFormDataMapper mapper) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public Class<SetEntityFormsData> commandType() {
        return SetEntityFormsData.class;
    }

    @Override
    public Optional<ProjectId> project(SetEntityFormsData command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(command.projectId());
    }

    @Override
    public Optional<Action> requiredAction(SetEntityFormsData command) {
        Objects.requireNonNull(command, "command");
        return Optional.of(Action.EDIT_ONTOLOGY);
    }

    @Override
    public SetEntityFormsData.Result handle(SetEntityFormsData command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        ProjectHandle handle = registry.get(command.projectId());
        OntologyKey target = settings.newEntitySettings(command.projectId()).targetOntology();
        // ADR-006: resolve entity and map forms under the read lock before generate/apply.
        PreparedSave prepared = handle.gate().read(() -> prepare(handle.runtime(), command));
        try {
            // BS-18: head is compared inside the generation lock by the three-arg apply.
            ChangeApplicationResult<OWLEntity> applied = handle.pipeline()
                    .apply(
                            context.user(),
                            new EntityFormChangeListGenerator(
                                    prepared.entity(), prepared.pristine(), prepared.edited(), target),
                            RevisionNumber.of(command.expectedHead()));
            RevisionNumber head = applied.revision().map(Revision::number).orElseGet(() -> head(handle));
            log.info(
                    "saved entity forms for {} in project {} at head {}",
                    command.entity(),
                    command.projectId(),
                    head.value());
            return new SetEntityFormsData.Result(head);
        } catch (StaleHeadException ex) {
            throw new ConflictException(STALE_HEAD, ex.getMessage());
        } catch (FormDataChangedException ex) {
            throw new ConflictException(FormDataChangedException.CODE, ex.getMessage());
        } catch (UnsupportedFormControlEditException ex) {
            throw new IllegalArgumentException(ex.getMessage(), ex);
        }
    }

    private PreparedSave prepare(ProjectRuntime runtime, SetEntityFormsData command) {
        if (runtime.isCorrupted()) {
            throw new IllegalStateException("project runtime is corrupted: " + command.projectId());
        }
        OWLEntity entity = find(runtime, command.entity()).orElseThrow(() -> new NotFoundException("entity not found"));
        Map<FormId, FormData> pristine = mapper.toKernel(command.pristine(), runtime.ontologies());
        Map<FormId, FormData> edited = mapper.toKernel(command.edited(), runtime.ontologies());
        return new PreparedSave(entity, pristine, edited);
    }

    private static Optional<OWLEntity> find(ProjectRuntime runtime, IRI iri) {
        OWLDataFactory data = runtime.ontologies().dataFactory();
        for (EntityType<?> type : LOOKUP_TYPES) {
            OWLEntity entity = data.getOWLEntity(cast(type), iri);
            if (runtime.ontologies().containsEntity(entity)) {
                return Optional.of(entity);
            }
        }
        return Optional.empty();
    }

    private static RevisionNumber head(ProjectHandle handle) {
        return handle.gate().read(() -> handle.runtime().head());
    }

    @SuppressWarnings("unchecked")
    private static EntityType<OWLEntity> cast(EntityType<?> type) {
        return (EntityType<OWLEntity>) type;
    }

    private record PreparedSave(OWLEntity entity, Map<FormId, FormData> pristine, Map<FormId, FormData> edited) {}
}
