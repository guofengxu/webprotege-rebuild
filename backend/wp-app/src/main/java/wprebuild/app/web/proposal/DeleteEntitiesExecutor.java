package wprebuild.app.web.proposal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.semanticweb.owlapi.model.IRI;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import wprebuild.app.access.Action;
import wprebuild.app.bus.Command;
import wprebuild.app.ontology.DeleteEntities;
import wprebuild.app.ontology.DescribeEntities;
import wprebuild.app.ontology.dto.EntityNode;
import wprebuild.app.proposal.ProposalExecutor;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;

/**
 * Restores {@link DeleteEntities} from a stored proposal (P8-07). Does not inject {@code CommandBus}.
 * Delete permissions stay in {@code DeleteEntitiesHandler}; {@code requiredActions} is empty so a
 * commenter can reach the handler and be released back to {@code PENDING} on {@code PERMISSION_DENIED}.
 */
@Component
public final class DeleteEntitiesExecutor implements ProposalExecutor<RevisionNumber> {

    public static final String TOOL = "propose_delete_entities";

    public static final int MAX_LISTED = 20;

    public static final int NAME_LIMIT = 60;

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public Command<RevisionNumber> toCommand(ProjectId project, JsonNode arguments) {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(arguments, "arguments");
        return new DeleteEntities(project, iris(arguments));
    }

    @Override
    public Set<Action> requiredActions(JsonNode arguments) {
        Objects.requireNonNull(arguments, "arguments");
        iris(arguments);
        return Set.of();
    }

    @Override
    public long revisionOf(RevisionNumber result) {
        return Objects.requireNonNull(result, "result").value();
    }

    public static JsonNode canonical(DeleteEntities command, JsonMapper json) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(json, "json mapper");
        ObjectNode node = json.createObjectNode();
        ArrayNode iris = node.putArray("iris");
        command.iris().stream().map(IRI::toString).sorted().forEach(iris::add);
        return node;
    }

    public static String summary(List<EntityNode> found, Set<IRI> requested, long headRevision) {
        Objects.requireNonNull(found, "found");
        Objects.requireNonNull(requested, "requested");
        List<EntityNode> nodes = new ArrayList<>(found);
        nodes.sort(Comparator.comparing(EntityNode::displayName, String::compareToIgnoreCase)
                .thenComparing(EntityNode::iri)
                .thenComparing(EntityNode::entityType));
        Set<String> present = new LinkedHashSet<>();
        for (EntityNode node : nodes) {
            present.add(node.iri());
        }
        int missing = 0;
        for (IRI iri : requested) {
            if (!present.contains(iri.toString())) {
                missing++;
            }
        }
        StringBuilder text = new StringBuilder();
        text.append("删除 ").append(nodes.size()).append(" 个实体");
        if (!nodes.isEmpty()) {
            text.append("：");
            int listed = Math.min(MAX_LISTED, nodes.size());
            for (int i = 0; i < listed; i++) {
                if (i > 0) {
                    text.append("、");
                }
                EntityNode node = nodes.get(i);
                text.append(quoted(node.displayName()))
                        .append("（")
                        .append(typeLabel(node.entityType()))
                        .append("，")
                        .append(node.iri())
                        .append("）");
            }
            int rest = nodes.size() - listed;
            if (rest > 0) {
                text.append("；另 ").append(rest).append(" 个");
            }
        }
        if (missing > 0) {
            text.append("；").append(missing).append(" 个不存在");
        }
        text.append("。提议基于修订 ").append(headRevision);
        return text.toString();
    }

    static Set<IRI> iris(JsonNode arguments) {
        JsonNode node = arguments.path("iris");
        if (!node.isArray()) {
            throw new IllegalArgumentException("iris must be an array");
        }
        if (node.isEmpty()) {
            throw new IllegalArgumentException("iris must not be empty");
        }
        if (node.size() > DescribeEntities.MAX_IRIS) {
            throw new IllegalArgumentException("iris must contain at most " + DescribeEntities.MAX_IRIS + " entries");
        }
        Set<IRI> values = new LinkedHashSet<>();
        for (JsonNode item : node) {
            if (item == null || item.isNull() || !item.isString()) {
                throw new IllegalArgumentException("iris entries must be strings");
            }
            values.add(absoluteIri(item.asString()));
        }
        if (values.isEmpty()) {
            throw new IllegalArgumentException("iris must not be empty");
        }
        return Set.copyOf(values);
    }

    private static IRI absoluteIri(String raw) {
        IRI value;
        try {
            value = IRI.create(raw);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("IRI is invalid");
        }
        if (!value.isAbsolute()) {
            throw new IllegalArgumentException("IRI must be absolute");
        }
        return value;
    }

    private static String quoted(String raw) {
        String text = sanitize(raw);
        if (text.length() > NAME_LIMIT) {
            text = text.substring(0, NAME_LIMIT);
        }
        return "「" + text + "」";
    }

    /** Strip format/control characters so a display name cannot reorder the following IRI. */
    private static String sanitize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            int type = Character.getType(cp);
            if (type != Character.FORMAT && type != Character.CONTROL && type != Character.SURROGATE) {
                out.append(
                        switch (cp) {
                            case '「', '」', '（', '）', '：', '"', '(', ')' -> " ";
                            default -> Character.toString(cp);
                        });
            }
            i += Character.charCount(cp);
        }
        return out.toString();
    }

    private static String typeLabel(String entityType) {
        return switch (entityType) {
            case "CLASS" -> "类";
            case "OBJECT_PROPERTY" -> "对象属性";
            case "DATA_PROPERTY" -> "数据属性";
            case "ANNOTATION_PROPERTY" -> "注解属性";
            case "NAMED_INDIVIDUAL" -> "个体";
            case "DATATYPE" -> "数据类型";
            default -> entityType;
        };
    }
}
