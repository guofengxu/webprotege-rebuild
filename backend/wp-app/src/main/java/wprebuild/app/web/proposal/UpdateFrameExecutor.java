package wprebuild.app.web.proposal;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import wprebuild.app.access.Action;
import wprebuild.app.bus.Command;
import wprebuild.app.ontology.UpdateAnnotationPropertyFrame;
import wprebuild.app.ontology.UpdateClassFrame;
import wprebuild.app.ontology.UpdateDataPropertyFrame;
import wprebuild.app.ontology.UpdateNamedIndividualFrame;
import wprebuild.app.ontology.UpdateObjectPropertyFrame;
import wprebuild.app.ontology.UpdatedFrame;
import wprebuild.app.proposal.ProposalExecutor;
import wprebuild.kernel.id.ProjectId;

/**
 * Restores an {@code Update*Frame} command from a stored proposal (ADR-015). Does not inject
 * {@code CommandBus}. Maps through {@code Update*Frame.Request} so this module does not name
 * {@code ontology.frame} types.
 *
 * <p>GateGuard facts: called by {@code ApproveChangeProposalHandler} ({@code List<ProposalExecutor>}),
 * {@code ProposalTools}, and Surefire {@code UpdateFrameExecutorTest}; Glob found
 * {@code CreateEntitiesExecutor} only as a sibling executor; no data files; user asked
 * 完成P8-06-propose-frame-tool.
 */
@Component
public final class UpdateFrameExecutor implements ProposalExecutor<Object> {

    public static final String TOOL = "propose_update_entity_frame";

    private final JsonMapper json;

    public UpdateFrameExecutor(JsonMapper json) {
        this.json = Objects.requireNonNull(json, "json mapper");
    }

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public Command<Object> toCommand(ProjectId project, JsonNode arguments) {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(arguments, "arguments");
        @SuppressWarnings("unchecked")
        Command<Object> command = (Command<Object>) command(
                project,
                text(arguments, "entityType"),
                fieldObject(arguments, "from"),
                fieldObject(arguments, "to"),
                json);
        return command;
    }

    @Override
    public Set<Action> requiredActions(JsonNode arguments) {
        Objects.requireNonNull(arguments, "arguments");
        normalize(text(arguments, "entityType"));
        return Set.of(Action.EDIT_ONTOLOGY);
    }

    @Override
    public long revisionOf(Object result) {
        Objects.requireNonNull(result, "result");
        if (result instanceof UpdateClassFrame.Result classResult) {
            return classResult.revision().value();
        }
        if (result instanceof UpdatedFrame<?> updated) {
            return updated.revision().value();
        }
        throw new IllegalArgumentException("unexpected frame update result");
    }

    public static Command<?> command(
            ProjectId project, String entityType, JsonNode from, JsonNode to, JsonMapper json) {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(json, "json mapper");
        return switch (normalize(entityType)) {
            case "class" -> {
                UpdateClassFrame.Request request = request(from, to, UpdateClassFrame.Request.class, json);
                yield new UpdateClassFrame(project, request.from(), request.to());
            }
            case "object-property" -> {
                UpdateObjectPropertyFrame.Request request =
                        request(from, to, UpdateObjectPropertyFrame.Request.class, json);
                yield new UpdateObjectPropertyFrame(project, request.from(), request.to());
            }
            case "data-property" -> {
                UpdateDataPropertyFrame.Request request =
                        request(from, to, UpdateDataPropertyFrame.Request.class, json);
                yield new UpdateDataPropertyFrame(project, request.from(), request.to());
            }
            case "annotation-property" -> {
                UpdateAnnotationPropertyFrame.Request request =
                        request(from, to, UpdateAnnotationPropertyFrame.Request.class, json);
                yield new UpdateAnnotationPropertyFrame(project, request.from(), request.to());
            }
            case "named-individual" -> {
                UpdateNamedIndividualFrame.Request request =
                        request(from, to, UpdateNamedIndividualFrame.Request.class, json);
                yield new UpdateNamedIndividualFrame(project, request.from(), request.to());
            }
            default -> throw new IllegalArgumentException("unsupported entity type: " + entityType);
        };
    }

    public static JsonNode canonical(String entityType, Object from, Object to, JsonMapper json) {
        Objects.requireNonNull(json, "json mapper");
        ObjectNode node = json.createObjectNode();
        node.put("entityType", normalize(entityType));
        node.set("from", json.valueToTree(Objects.requireNonNull(from, "from")));
        node.set("to", json.valueToTree(Objects.requireNonNull(to, "to")));
        return node;
    }

    public static JsonNode canonical(Command<?> command, JsonMapper json) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(json, "json mapper");
        return switch (command) {
            case UpdateClassFrame update -> canonical("class", update.from(), update.to(), json);
            case UpdateObjectPropertyFrame update -> canonical("object-property", update.from(), update.to(), json);
            case UpdateDataPropertyFrame update -> canonical("data-property", update.from(), update.to(), json);
            case UpdateAnnotationPropertyFrame update ->
                canonical("annotation-property", update.from(), update.to(), json);
            case UpdateNamedIndividualFrame update -> canonical("named-individual", update.from(), update.to(), json);
            default -> throw new IllegalArgumentException("unsupported frame command");
        };
    }

    public static String summary(Command<?> command, JsonMapper json) {
        JsonNode node = canonical(command, json);
        return FrameDiffSummary.of(text(node, "entityType"), node.get("from"), node.get("to"));
    }

    static String normalize(String entityType) {
        if (entityType == null || entityType.isBlank()) {
            throw new IllegalArgumentException("entityType is required");
        }
        String type = entityType.strip().toLowerCase(Locale.ROOT);
        return switch (type) {
            case "class", "object-property", "data-property", "annotation-property", "named-individual" -> type;
            default ->
                throw new IllegalArgumentException(
                        "entityType must be class, object-property, data-property, annotation-property, or named-individual");
        };
    }

    private static <T> T request(JsonNode from, JsonNode to, Class<T> type, JsonMapper json) {
        ObjectNode body = json.createObjectNode();
        body.set("from", requireObject(from, "from"));
        body.set("to", requireObject(to, "to"));
        try {
            T value = json.convertValue(body, type);
            if (value == null) {
                throw new IllegalArgumentException("frame is required");
            }
            return value;
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("frame is invalid", failure);
        }
    }

    private static JsonNode fieldObject(JsonNode arguments, String field) {
        return requireObject(arguments.get(field), field);
    }

    private static JsonNode requireObject(JsonNode node, String field) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            throw new IllegalArgumentException(field + " is required");
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException(field + " must be an object");
        }
        return node;
    }

    private static String text(JsonNode arguments, String field) {
        JsonNode node = arguments.get(field);
        if (node == null || node.isNull() || node.isMissingNode()) {
            throw new IllegalArgumentException(field + " is required");
        }
        String value = node.asString();
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.strip();
    }
}
