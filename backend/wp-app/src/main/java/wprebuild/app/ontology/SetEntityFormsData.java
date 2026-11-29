package wprebuild.app.ontology;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.semanticweb.owlapi.model.IRI;
import wprebuild.app.bus.Command;
import wprebuild.app.ontology.EntityFormsResult.EntityFormData;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;

/**
 * Saves pristine/edited entity form data under {@code expectedHead} (BS-18 / P6-73).
 *
 * <p>GateGuard facts: called by {@code EntityFormsController} and {@code SetEntityFormsDataHandler};
 * Glob found none for production stubs (only SetEntityFormsApiTest); no data files; user asked
 * {@code 完成 P6-73 任务卡}.
 */
public record SetEntityFormsData(
        ProjectId projectId,
        IRI entity,
        long expectedHead,
        Map<UUID, EntityFormData> pristine,
        Map<UUID, EntityFormData> edited)
        implements Command<SetEntityFormsData.Result> {

    public SetEntityFormsData {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(entity, "entity");
        if (!entity.isAbsolute()) {
            throw new IllegalArgumentException("IRI must be absolute");
        }
        if (expectedHead < 0) {
            throw new IllegalArgumentException("expectedHead must be non-negative");
        }
        pristine = copyForms(pristine, "pristine");
        edited = copyForms(edited, "edited");
    }

    public static SetEntityFormsData of(ProjectId projectId, Request body) {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(body, "body");
        return new SetEntityFormsData(
                projectId,
                entityIri(body.entity()),
                body.expectedHead(),
                index(body.pristine(), "pristine"),
                index(body.edited(), "edited"));
    }

    /** JSON body of {@code PUT /api/projects/{id}/entity-forms}. */
    @Schema(
            name = "SetEntityFormsDataRequest",
            requiredProperties = {"entity", "expectedHead", "pristine", "edited"})
    public record Request(
            String entity, Long expectedHead, List<EntityFormData> pristine, List<EntityFormData> edited) {

        public Request {
            Objects.requireNonNull(entity, "entity");
            Objects.requireNonNull(expectedHead, "expectedHead");
            if (expectedHead < 0) {
                throw new IllegalArgumentException("expectedHead must be non-negative");
            }
            pristine = List.copyOf(Objects.requireNonNull(pristine, "pristine"));
            edited = List.copyOf(Objects.requireNonNull(edited, "edited"));
        }
    }

    public record Result(RevisionNumber head) {

        public Result {
            Objects.requireNonNull(head, "head");
        }

        public Body body() {
            return new Body(head.value());
        }
    }

    @Schema(
            name = "SetEntityFormsDataResult",
            requiredProperties = {"head"})
    public record Body(long head) {}

    private static IRI entityIri(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("entity is required");
        }
        IRI iri = IRI.create(raw.strip());
        if (!iri.isAbsolute()) {
            throw new IllegalArgumentException("entity must be an absolute IRI");
        }
        return iri;
    }

    private static Map<UUID, EntityFormData> index(List<EntityFormData> forms, String label) {
        Objects.requireNonNull(forms, label);
        Map<UUID, EntityFormData> indexed = new LinkedHashMap<>();
        for (EntityFormData form : forms) {
            Objects.requireNonNull(form, label + " form");
            if (indexed.put(form.formId(), form) != null) {
                throw new IllegalArgumentException("duplicate formId in " + label + ": " + form.formId());
            }
        }
        return Map.copyOf(indexed);
    }

    private static Map<UUID, EntityFormData> copyForms(Map<UUID, EntityFormData> forms, String label) {
        Objects.requireNonNull(forms, label);
        Map<UUID, EntityFormData> copy = new LinkedHashMap<>();
        for (Map.Entry<UUID, EntityFormData> entry : forms.entrySet()) {
            Objects.requireNonNull(entry.getKey(), label + " form id");
            Objects.requireNonNull(entry.getValue(), label + " form");
            if (!entry.getKey().equals(entry.getValue().formId())) {
                throw new IllegalArgumentException(label + " map key does not match formId");
            }
            copy.put(entry.getKey(), entry.getValue());
        }
        return Map.copyOf(copy);
    }
}
