package wprebuild.app.ontology.form;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLEntity;
import org.semanticweb.owlapi.model.OWLLiteral;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import wprebuild.app.ontology.EntityFormsResult.EntityFormData;
import wprebuild.app.ontology.EntityFormsResult.EntityFormFieldValue;
import wprebuild.app.ontology.frame.LiteralValue;
import wprebuild.app.ontology.frame.ValueNode;
import wprebuild.kernel.form.FormControlType;
import wprebuild.kernel.form.FormData;
import wprebuild.kernel.form.FormDescriptor;
import wprebuild.kernel.form.FormFieldDescriptor;
import wprebuild.kernel.form.FormFieldId;
import wprebuild.kernel.form.FormFieldValue;
import wprebuild.kernel.form.FormId;
import wprebuild.kernel.form.OwlBinding;
import wprebuild.kernel.form.OwlPropertyBinding;
import wprebuild.kernel.form.UnsupportedOwlBinding;
import wprebuild.kernel.ontology.ProjectOntologies;

/**
 * Converts shared {@link EntityFormData} DTOs (P6-69) into kernel {@link FormData} for BS-18 saves.
 *
 * <p>GateGuard facts: called by {@code SetEntityFormsDataHandler}; Glob found zero
 * EntityFormDataMapper.java; no data files; user asked {@code 完成 P6-73 任务卡}.
 */
@Component
public final class EntityFormDataMapper {

    private static final List<EntityType<?>> PROPERTY_TYPES =
            List.of(EntityType.ANNOTATION_PROPERTY, EntityType.DATA_PROPERTY, EntityType.OBJECT_PROPERTY);

    public Map<FormId, FormData> toKernel(Map<UUID, EntityFormData> forms, ProjectOntologies ontologies) {
        Objects.requireNonNull(forms, "forms");
        Objects.requireNonNull(ontologies, "ontologies");
        Map<FormId, FormData> mapped = new LinkedHashMap<>();
        for (Map.Entry<UUID, EntityFormData> entry : forms.entrySet()) {
            FormData form = toKernel(entry.getValue(), ontologies);
            mapped.put(form.formId(), form);
        }
        return Map.copyOf(mapped);
    }

    public FormData toKernel(EntityFormData form, ProjectOntologies ontologies) {
        Objects.requireNonNull(form, "form");
        Objects.requireNonNull(ontologies, "ontologies");
        FormId formId = new FormId(form.formId());
        FormDescriptor descriptor = descriptor(formId, form.descriptor(), ontologies);
        List<FormFieldValue> values = new ArrayList<>();
        LinkedHashMap<FormFieldId, FormFieldValue> byField = new LinkedHashMap<>();
        for (EntityFormFieldValue value : form.values()) {
            FormFieldId fieldId = new FormFieldId(value.fieldId());
            FormFieldValue mapped = new FormFieldValue(fieldId, literal(value.value(), ontologies));
            if (byField.put(fieldId, mapped) != null) {
                throw new IllegalArgumentException("duplicate fieldId: " + fieldId.value());
            }
            values.add(mapped);
        }
        return FormData.of(formId, descriptor, values);
    }

    private static FormDescriptor descriptor(FormId formId, JsonNode node, ProjectOntologies ontologies) {
        Objects.requireNonNull(node, "descriptor");
        if (!node.isObject()) {
            throw new IllegalArgumentException("descriptor must be a JSON object");
        }
        UUID declared = uuid(node.get("formId"), "descriptor.formId");
        if (!formId.value().equals(declared)) {
            throw new IllegalArgumentException("formId does not match descriptor.formId");
        }
        JsonNode fields = node.get("fields");
        if (fields == null || !fields.isArray()) {
            throw new IllegalArgumentException("descriptor.fields must be an array");
        }
        List<FormFieldDescriptor> parsed = new ArrayList<>();
        for (JsonNode field : fields) {
            parsed.add(fieldDescriptor(field, ontologies));
        }
        return new FormDescriptor(formId, parsed);
    }

    private static FormFieldDescriptor fieldDescriptor(JsonNode field, ProjectOntologies ontologies) {
        if (field == null || !field.isObject()) {
            throw new IllegalArgumentException("descriptor field must be an object");
        }
        FormFieldId id = new FormFieldId(uuid(field.get("id"), "field.id"));
        FormControlType control = controlType(field);
        OwlBinding binding = binding(field.get("owlBinding"), ontologies);
        return new FormFieldDescriptor(id, control, binding);
    }

    private static FormControlType controlType(JsonNode field) {
        JsonNode control = field.get("control");
        if (control == null || !control.isObject()) {
            throw new IllegalArgumentException("field.control is required");
        }
        String type = text(control.get("type"), "field.control.type");
        return switch (type) {
            case "TEXT" -> FormControlType.TEXT;
            case "NUMBER" -> FormControlType.NUMBER;
            default -> FormControlType.OTHER;
        };
    }

    private static OwlBinding binding(JsonNode node, ProjectOntologies ontologies) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return new UnsupportedOwlBinding("NONE");
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("owlBinding must be an object");
        }
        String type = text(node.get("type"), "owlBinding.type");
        if (!"PROPERTY".equals(type)) {
            return new UnsupportedOwlBinding(type);
        }
        String property = text(node.get("property"), "owlBinding.property");
        IRI iri = IRI.create(property);
        if (!iri.isAbsolute()) {
            throw new IllegalArgumentException("owlBinding.property must be an absolute IRI");
        }
        return new OwlPropertyBinding(resolveProperty(ontologies, iri));
    }

    private static OWLEntity resolveProperty(ProjectOntologies ontologies, IRI iri) {
        OWLDataFactory data = ontologies.dataFactory();
        for (EntityType<?> type : PROPERTY_TYPES) {
            OWLEntity entity = data.getOWLEntity(cast(type), iri);
            if (ontologies.containsEntity(entity)) {
                return entity;
            }
        }
        // Built-in annotation properties (e.g. rdfs:comment) may lack a declaration axiom.
        return data.getOWLAnnotationProperty(iri);
    }

    private static Optional<OWLLiteral> literal(Optional<ValueNode> value, ProjectOntologies ontologies) {
        Objects.requireNonNull(value, "value");
        if (value.isEmpty()) {
            return Optional.empty();
        }
        ValueNode node = value.orElseThrow();
        if (!(node instanceof LiteralValue literal)) {
            throw new IllegalArgumentException("form field value must be a literal");
        }
        OWLDataFactory data = ontologies.dataFactory();
        if (literal.lang().isPresent()) {
            return Optional.of(
                    data.getOWLLiteral(literal.lexical(), literal.lang().orElseThrow()));
        }
        return Optional.of(data.getOWLLiteral(literal.lexical(), data.getOWLDatatype(IRI.create(literal.datatype()))));
    }

    private static UUID uuid(JsonNode node, String label) {
        String raw = text(node, label);
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(label + " is not a UUID");
        }
    }

    private static String text(JsonNode node, String label) {
        if (node == null || node.isNull() || node.isMissingNode() || !node.isString()) {
            throw new IllegalArgumentException(label + " is required");
        }
        String value = node.asString();
        if (value.isBlank()) {
            throw new IllegalArgumentException(label + " is blank");
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static EntityType<OWLEntity> cast(EntityType<?> type) {
        return (EntityType<OWLEntity>) type;
    }
}
