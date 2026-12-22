package wprebuild.app.web.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import wprebuild.app.access.ApiKeyScope;
import wprebuild.app.bus.Command;
import wprebuild.app.bus.CommandBus;
import wprebuild.app.ontology.CreateEntities;
import wprebuild.app.ontology.DeleteEntities;
import wprebuild.app.ontology.DescribeEntities;
import wprebuild.app.ontology.EntityActions;
import wprebuild.app.ontology.GetAnnotationPropertyFrame;
import wprebuild.app.ontology.GetClassFrame;
import wprebuild.app.ontology.GetDataPropertyFrame;
import wprebuild.app.ontology.GetObjectPropertyFrame;
import wprebuild.app.ontology.ListRevisions;
import wprebuild.app.ontology.dto.EntityNode;
import wprebuild.app.proposal.ChangeProposal;
import wprebuild.app.proposal.CreateChangeProposal;
import wprebuild.app.proposal.GetOwnKeyProposal;
import wprebuild.app.proposal.ListOwnKeyProposals;
import wprebuild.app.proposal.OwnKeyProposal;
import wprebuild.app.proposal.ProposalProperties;
import wprebuild.app.proposal.ProposalState;
import wprebuild.app.proposal.ProposalTextPolicy;
import wprebuild.app.revision.RevisionPage;
import wprebuild.app.web.proposal.CreateEntitiesExecutor;
import wprebuild.app.web.proposal.DeleteEntitiesExecutor;
import wprebuild.app.web.proposal.UpdateFrameExecutor;
import wprebuild.app.web.security.ApiKeyCapabilityFilter;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.UserId;

/** MCP write tools that create change proposals. */
public final class ProposalTools {

    static final String PROPOSE_CREATE_ENTITIES = CreateEntitiesExecutor.TOOL;

    static final String PROPOSE_UPDATE_ENTITY_FRAME = UpdateFrameExecutor.TOOL;

    static final String PROPOSE_DELETE_ENTITIES = DeleteEntitiesExecutor.TOOL;

    static final String LIST_CHANGE_PROPOSALS = "list_change_proposals";

    static final String GET_CHANGE_PROPOSAL = "get_change_proposal";

    static final int MAX_NAMES = 50;

    static final int MAX_DESCRIPTION = 500;

    static final int NAME_LIMIT = 60;

    private final CommandBus bus;
    private final JsonMapper json;
    private final McpResultLimits limits;
    private final ProposalProperties properties;

    ProposalTools(CommandBus bus, JsonMapper json, McpResultLimits limits, ProposalProperties properties) {
        this.bus = Objects.requireNonNull(bus, "command bus");
        this.json = Objects.requireNonNull(json, "json mapper");
        this.limits = Objects.requireNonNull(limits, "result limits");
        this.properties = Objects.requireNonNull(properties, "proposal properties");
    }

    List<ToolBinding> bindings() {
        return List.of(
                new ToolBinding(definition(), this::call),
                new ToolBinding(updateDefinition(), this::proposeUpdate),
                new ToolBinding(deleteDefinition(), this::proposeDelete),
                new ToolBinding(listDefinition(), this::listOwn),
                new ToolBinding(getDefinition(), this::getOwn));
    }

    Tool definition() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("projectId", stringProp("Project id"));
        properties.put(
                "entityType",
                enumProp(
                        "OWL entity type (same tokens as REST createEntities)",
                        List.of(
                                "CLASS",
                                "OBJECT_PROPERTY",
                                "DATA_PROPERTY",
                                "ANNOTATION_PROPERTY",
                                "NAMED_INDIVIDUAL")));
        Map<String, Object> names = new LinkedHashMap<>();
        names.put("type", "array");
        names.put("description", "Entity names to create (1–" + MAX_NAMES + ")");
        names.put("minItems", 1);
        names.put("maxItems", MAX_NAMES);
        names.put("items", Map.of("type", "string"));
        properties.put("names", names);
        properties.put("lang", stringProp("Optional language tag for labels"));
        Map<String, Object> parents = new LinkedHashMap<>();
        parents.put("type", "array");
        parents.put("description", "Absolute IRIs of parent entities");
        parents.put("items", Map.of("type", "string"));
        properties.put("parents", parents);
        Map<String, Object> description = stringProp("Optional agent note (plain text, at most " + MAX_DESCRIPTION
                + " characters). Stored separately; not used in the summary.");
        description.put("maxLength", MAX_DESCRIPTION);
        properties.put("description", description);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("projectId", "entityType", "names"));
        schema.put("additionalProperties", false);
        return Tool.builder(PROPOSE_CREATE_ENTITIES, schema)
                .description(
                        "Propose creating entities. The proposal is not applied until a person approves it in the Web UI.")
                .build();
    }

    CallToolResult call(McpTransportContext context, CallToolRequest request) {
        try {
            ApiKeyScope scope = McpUserContext.requireScope(context);
            if (!scope.allowsProposals()) {
                return McpToolErrors.coded(
                        ApiKeyCapabilityFilter.API_KEY_SCOPE, "API key scope does not allow proposing changes", json);
            }
            UserId user = McpUserContext.requireUser(context);
            UUID keyId = McpUserContext.requireKeyId(context);
            Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
            ProjectId projectId = ProjectId.of(requireText(arguments.get("projectId"), "projectId"));
            List<String> names = parseNames(arguments.get("names"));
            Optional<String> lang = optionalText(arguments.get("lang"));
            Set<IRI> parents = parseParents(arguments.get("parents"));
            String description = parseDescription(arguments.get("description"));
            EntityType<?> entityType = EntityActions.parse(requireText(arguments.get("entityType"), "entityType"));
            CreateEntities validated = new CreateEntities(projectId, entityType, names, lang, parents);
            JsonNode canonical = canonicalArguments(validated);
            ProposalTextPolicy.requireAllowed(canonical, description, properties.maxArgumentBytes(), json);
            long head = headRevision(user, projectId);
            String summary = summary(user, projectId, validated);
            ChangeProposal stored = bus.execute(
                    user,
                    new CreateChangeProposal(
                            projectId, PROPOSE_CREATE_ENTITIES, canonical, summary, description, head, keyId));
            return limits.encode(
                    new ProposedChange(
                            stored.proposalId(), stored.status().name(), stored.expiresAt(), stored.summary()),
                    McpResultLimits.HINT_PAGE);
        } catch (Exception failure) {
            return McpToolErrors.from(failure, json);
        }
    }

    private Tool updateDefinition() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("projectId", stringProp("Project id"));
        properties.put(
                "entityType",
                enumProp(
                        "OWL entity type (same tokens as get_entity_frame)",
                        List.of(
                                "class",
                                "object-property",
                                "data-property",
                                "annotation-property",
                                "named-individual")));
        properties.put(
                "from", objectProp("Frame the agent started from (same shape as REST Update*Frame.Request.from)"));
        properties.put("to", objectProp("Edited frame (same shape as REST Update*Frame.Request.to)"));
        Map<String, Object> description = stringProp("Optional agent note (plain text, at most " + MAX_DESCRIPTION
                + " characters). Stored separately; not used in the summary.");
        description.put("maxLength", MAX_DESCRIPTION);
        properties.put("description", description);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("projectId", "entityType", "from", "to"));
        schema.put("additionalProperties", false);
        return Tool.builder(PROPOSE_UPDATE_ENTITY_FRAME, schema)
                .description(
                        "Propose updating one entity frame. The proposal is not applied until a person approves it in the Web UI. Approval compares from with the stored frame (FRAME_CHANGED on conflict).")
                .build();
    }

    private CallToolResult proposeUpdate(McpTransportContext context, CallToolRequest request) {
        try {
            ApiKeyScope scope = McpUserContext.requireScope(context);
            if (!scope.allowsProposals()) {
                return McpToolErrors.coded(
                        ApiKeyCapabilityFilter.API_KEY_SCOPE, "API key scope does not allow proposing changes", json);
            }
            UserId user = McpUserContext.requireUser(context);
            UUID keyId = McpUserContext.requireKeyId(context);
            Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
            ProjectId projectId = ProjectId.of(requireText(arguments.get("projectId"), "projectId"));
            String entityType = requireText(arguments.get("entityType"), "entityType");
            JsonNode from = requireObjectArgument(arguments.get("from"), "from");
            JsonNode to = requireObjectArgument(arguments.get("to"), "to");
            String description = parseDescription(arguments.get("description"));
            Command<?> validated = UpdateFrameExecutor.command(projectId, entityType, from, to, json);
            JsonNode canonical = UpdateFrameExecutor.canonical(validated, json);
            ProposalTextPolicy.requireAllowed(canonical, description, properties.maxArgumentBytes(), json);
            long head = headRevision(user, projectId);
            String summary = UpdateFrameExecutor.summary(validated, json);
            ChangeProposal stored = bus.execute(
                    user,
                    new CreateChangeProposal(
                            projectId, PROPOSE_UPDATE_ENTITY_FRAME, canonical, summary, description, head, keyId));
            return limits.encode(
                    new ProposedChange(
                            stored.proposalId(), stored.status().name(), stored.expiresAt(), stored.summary()),
                    McpResultLimits.HINT_PAGE);
        } catch (Exception failure) {
            return McpToolErrors.from(failure, json);
        }
    }

    private Tool deleteDefinition() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("projectId", stringProp("Project id"));
        Map<String, Object> iris = new LinkedHashMap<>();
        iris.put("type", "array");
        iris.put("description", "Absolute IRIs to delete (1–" + DescribeEntities.MAX_IRIS + ")");
        iris.put("minItems", 1);
        iris.put("maxItems", DescribeEntities.MAX_IRIS);
        iris.put("items", Map.of("type", "string"));
        properties.put("iris", iris);
        Map<String, Object> description = stringProp("Optional agent note (plain text, at most " + MAX_DESCRIPTION
                + " characters). Stored separately; not used in the summary.");
        description.put("maxLength", MAX_DESCRIPTION);
        properties.put("description", description);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("projectId", "iris"));
        schema.put("additionalProperties", false);
        return Tool.builder(PROPOSE_DELETE_ENTITIES, schema)
                .description(
                        "Propose deleting entities. The proposal is not applied until a person approves it in the Web UI. Missing IRIs are listed in the summary and do not block creating the proposal.")
                .build();
    }

    private CallToolResult proposeDelete(McpTransportContext context, CallToolRequest request) {
        try {
            ApiKeyScope scope = McpUserContext.requireScope(context);
            if (!scope.allowsProposals()) {
                return McpToolErrors.coded(
                        ApiKeyCapabilityFilter.API_KEY_SCOPE, "API key scope does not allow proposing changes", json);
            }
            UserId user = McpUserContext.requireUser(context);
            UUID keyId = McpUserContext.requireKeyId(context);
            Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
            ProjectId projectId = ProjectId.of(requireText(arguments.get("projectId"), "projectId"));
            Set<IRI> iris = parseIris(arguments.get("iris"));
            String description = parseDescription(arguments.get("description"));
            DeleteEntities validated = new DeleteEntities(projectId, iris);
            JsonNode canonical = DeleteEntitiesExecutor.canonical(validated, json);
            ProposalTextPolicy.requireAllowed(canonical, description, properties.maxArgumentBytes(), json);
            long head = headRevision(user, projectId);
            List<EntityNode> found = bus.execute(user, new DescribeEntities(projectId, validated.iris()));
            String summary = DeleteEntitiesExecutor.summary(found, validated.iris(), head);
            ChangeProposal stored = bus.execute(
                    user,
                    new CreateChangeProposal(
                            projectId, PROPOSE_DELETE_ENTITIES, canonical, summary, description, head, keyId));
            return limits.encode(
                    new ProposedChange(
                            stored.proposalId(), stored.status().name(), stored.expiresAt(), stored.summary()),
                    McpResultLimits.HINT_PAGE);
        } catch (Exception failure) {
            return McpToolErrors.from(failure, json);
        }
    }

    private Tool listDefinition() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("projectId", stringProp("Project id"));
        properties.put(
                "state",
                enumProp(
                        "Optional read-out state filter",
                        List.of("PENDING", "EXECUTING", "APPLIED", "FAILED", "REJECTED", "EXPIRED", "UNKNOWN")));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("projectId"));
        schema.put("additionalProperties", false);
        return Tool.builder(LIST_CHANGE_PROPOSALS, schema)
                .description(
                        "List change proposals created with the current API key (newest 50). Does not include arguments or the agent description.")
                .build();
    }

    private Tool getDefinition() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("projectId", stringProp("Project id"));
        properties.put("proposalId", stringProp("Proposal id"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("projectId", "proposalId"));
        schema.put("additionalProperties", false);
        return Tool.builder(GET_CHANGE_PROPOSAL, schema)
                .description(
                        "Get one change proposal created with the current API key. Other keys and users are treated as not found. Does not include arguments or the agent description.")
                .build();
    }

    private CallToolResult listOwn(McpTransportContext context, CallToolRequest request) {
        try {
            UUID keyId = McpUserContext.requireKeyId(context);
            UserId user = McpUserContext.requireUser(context);
            Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
            ProjectId projectId = ProjectId.of(requireText(arguments.get("projectId"), "projectId"));
            ProposalState state = parseState(arguments.get("state"));
            List<OwnKeyProposal> rows = bus.execute(user, new ListOwnKeyProposals(projectId, keyId, state));
            return limits.encode(rows, McpResultLimits.HINT_PAGE);
        } catch (Exception failure) {
            return McpToolErrors.from(failure, json);
        }
    }

    private CallToolResult getOwn(McpTransportContext context, CallToolRequest request) {
        try {
            UUID keyId = McpUserContext.requireKeyId(context);
            UserId user = McpUserContext.requireUser(context);
            Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
            ProjectId projectId = ProjectId.of(requireText(arguments.get("projectId"), "projectId"));
            UUID proposalId = parseUuid(arguments.get("proposalId"), "proposalId");
            OwnKeyProposal row = bus.execute(user, new GetOwnKeyProposal(projectId, proposalId, keyId));
            return limits.encode(row, McpResultLimits.HINT_PAGE);
        } catch (Exception failure) {
            return McpToolErrors.from(failure, json);
        }
    }

    private JsonNode canonicalArguments(CreateEntities command) {
        ObjectNode node = json.createObjectNode();
        node.put("entityType", typeToken(command.entityType()));
        ArrayNode names = node.putArray("names");
        command.names().forEach(names::add);
        command.lang().ifPresentOrElse(value -> node.put("lang", value), () -> node.putNull("lang"));
        ArrayNode parentIris = node.putArray("parents");
        command.parents().stream().map(IRI::toString).sorted().forEach(parentIris::add);
        return node;
    }

    private long headRevision(UserId user, ProjectId projectId) {
        RevisionPage page = bus.execute(user, new ListRevisions(projectId, 0, 1));
        if (page.revisions().isEmpty()) {
            return 0;
        }
        return page.revisions().getFirst().revNo();
    }

    private String summary(UserId user, ProjectId projectId, CreateEntities command) {
        String typeLabel = typeLabel(command.entityType());
        String names = command.names().stream()
                .map(ProposalTools::quoted)
                .reduce((left, right) -> left + "、" + right)
                .orElse("");
        String created = "创建 " + command.names().size() + " 个" + typeLabel + "：" + names;
        if (command.parents().isEmpty()) {
            return created;
        }
        List<String> parentBits = new ArrayList<>();
        for (IRI parent : command.parents()) {
            parentBits.add(quoted(displayName(user, projectId, command.entityType(), parent)) + "（" + parent + "）");
        }
        return "在" + String.join("、", parentBits) + "下" + created;
    }

    private String displayName(UserId user, ProjectId projectId, EntityType<?> type, IRI iri) {
        try {
            Object frame = frame(user, projectId, type, iri);
            if (frame != null) {
                String name = json.valueToTree(frame)
                        .path("subject")
                        .path("displayName")
                        .asString();
                if (name != null && !name.isBlank()) {
                    return name;
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to the IRI when the parent is missing or unreadable.
        }
        return iri.toString();
    }

    /**
     * Loads the parent frame as {@code Object} so this module does not call {@code ontology.frame}
     * types, which are not a named interface (same pattern as {@link BrowseTools}).
     */
    private Object frame(UserId user, ProjectId projectId, EntityType<?> type, IRI iri) {
        if (EntityType.CLASS.equals(type) || EntityType.NAMED_INDIVIDUAL.equals(type)) {
            return bus.execute(user, new GetClassFrame(projectId, iri));
        }
        if (EntityType.OBJECT_PROPERTY.equals(type)) {
            return bus.execute(user, new GetObjectPropertyFrame(projectId, iri));
        }
        if (EntityType.DATA_PROPERTY.equals(type)) {
            return bus.execute(user, new GetDataPropertyFrame(projectId, iri));
        }
        if (EntityType.ANNOTATION_PROPERTY.equals(type)) {
            return bus.execute(user, new GetAnnotationPropertyFrame(projectId, iri));
        }
        return null;
    }

    private static List<String> parseNames(Object raw) {
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("names is required");
        }
        if (list.isEmpty()) {
            throw new IllegalArgumentException("names must not be empty");
        }
        if (list.size() > MAX_NAMES) {
            throw new IllegalArgumentException("names must contain at most " + MAX_NAMES + " entries");
        }
        List<String> names = new ArrayList<>();
        for (Object item : list) {
            if (item == null) {
                throw new IllegalArgumentException("names entries must be strings");
            }
            names.add(String.valueOf(item));
        }
        return List.copyOf(names);
    }

    private static Set<IRI> parseIris(Object raw) {
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("iris is required");
        }
        if (list.isEmpty()) {
            throw new IllegalArgumentException("iris must not be empty");
        }
        if (list.size() > DescribeEntities.MAX_IRIS) {
            throw new IllegalArgumentException("iris must contain at most " + DescribeEntities.MAX_IRIS + " entries");
        }
        Set<IRI> iris = new LinkedHashSet<>();
        for (Object item : list) {
            if (item == null) {
                throw new IllegalArgumentException("iris entries must be strings");
            }
            IRI iri;
            try {
                iri = IRI.create(String.valueOf(item));
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("IRI is invalid");
            }
            if (!iri.isAbsolute()) {
                throw new IllegalArgumentException("IRI must be absolute");
            }
            iris.add(iri);
        }
        return Set.copyOf(iris);
    }

    private static Set<IRI> parseParents(Object raw) {
        if (raw == null) {
            return Set.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("parents must be an array");
        }
        Set<IRI> parents = new LinkedHashSet<>();
        for (Object item : list) {
            if (item == null) {
                throw new IllegalArgumentException("parents entries must be strings");
            }
            IRI iri;
            try {
                iri = IRI.create(String.valueOf(item));
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("parent IRI is invalid");
            }
            if (!iri.isAbsolute()) {
                throw new IllegalArgumentException("parent IRI must be absolute");
            }
            parents.add(iri);
        }
        return Set.copyOf(parents);
    }

    private static String parseDescription(Object raw) {
        if (raw == null) {
            return "";
        }
        String text = String.valueOf(raw);
        if (text.length() > MAX_DESCRIPTION) {
            throw new IllegalArgumentException("description must be at most " + MAX_DESCRIPTION + " characters");
        }
        return text;
    }

    private static Optional<String> optionalText(Object raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String text = String.valueOf(raw).strip();
        return text.isEmpty() ? Optional.empty() : Optional.of(text);
    }

    private static String requireText(Object raw, String field) {
        if (raw == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        String text = String.valueOf(raw).strip();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return text;
    }

    private static UUID parseUuid(Object raw, String field) {
        String text = requireText(raw, field);
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(field + " is invalid");
        }
    }

    private static ProposalState parseState(Object raw) {
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).strip();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return ProposalState.valueOf(text);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("state is invalid");
        }
    }

    private static String typeToken(EntityType<?> type) {
        if (EntityType.CLASS.equals(type)) {
            return "CLASS";
        }
        if (EntityType.OBJECT_PROPERTY.equals(type)) {
            return "OBJECT_PROPERTY";
        }
        if (EntityType.DATA_PROPERTY.equals(type)) {
            return "DATA_PROPERTY";
        }
        if (EntityType.ANNOTATION_PROPERTY.equals(type)) {
            return "ANNOTATION_PROPERTY";
        }
        if (EntityType.NAMED_INDIVIDUAL.equals(type)) {
            return "NAMED_INDIVIDUAL";
        }
        throw new IllegalArgumentException("unsupported entity type: " + type.getPrintName());
    }

    private static String typeLabel(EntityType<?> type) {
        if (EntityType.CLASS.equals(type)) {
            return "类";
        }
        if (EntityType.OBJECT_PROPERTY.equals(type)) {
            return "对象属性";
        }
        if (EntityType.DATA_PROPERTY.equals(type)) {
            return "数据属性";
        }
        if (EntityType.ANNOTATION_PROPERTY.equals(type)) {
            return "注解属性";
        }
        if (EntityType.NAMED_INDIVIDUAL.equals(type)) {
            return "个体";
        }
        return type.getPrintName();
    }

    private static String quoted(String raw) {
        String text = raw == null ? "" : raw;
        if (text.length() > NAME_LIMIT) {
            text = text.substring(0, NAME_LIMIT);
        }
        return "「" + text + "」";
    }

    private JsonNode requireObjectArgument(Object raw, String field) {
        if (raw == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        JsonNode node = json.valueToTree(raw);
        if (node == null || node.isNull() || node.isMissingNode() || !node.isObject()) {
            throw new IllegalArgumentException(field + " must be an object");
        }
        return node;
    }

    private static Map<String, Object> stringProp(String description) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("type", "string");
        property.put("description", description);
        return property;
    }

    private static Map<String, Object> objectProp(String description) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("type", "object");
        property.put("description", description);
        property.put("additionalProperties", true);
        return property;
    }

    private static Map<String, Object> enumProp(String description, List<String> values) {
        Map<String, Object> property = stringProp(description);
        property.put("enum", values);
        return property;
    }

    public record ProposedChange(UUID proposalId, String status, Instant expiresAt, String summary) {}

    record ToolBinding(Tool definition, BiFunction<McpTransportContext, CallToolRequest, CallToolResult> handler) {}
}
