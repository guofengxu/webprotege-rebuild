package wprebuild.app.web.proposal;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.semanticweb.owlapi.model.EntityType;
import org.semanticweb.owlapi.model.IRI;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import wprebuild.app.access.Action;
import wprebuild.app.bus.Command;
import wprebuild.app.ontology.CreateEntities;
import wprebuild.app.ontology.EntityActions;
import wprebuild.app.proposal.ProposalExecutor;
import wprebuild.kernel.id.ProjectId;

/** Restores {@link CreateEntities} from a stored proposal (ADR-015). */
@Component
public final class CreateEntitiesExecutor implements ProposalExecutor<CreateEntities.Result> {

    public static final String TOOL = "propose_create_entities";

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public Command<CreateEntities.Result> toCommand(ProjectId project, JsonNode arguments) {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(arguments, "arguments");
        return new CreateEntities(
                project, entityType(arguments), names(arguments), lang(arguments), parents(arguments));
    }

    @Override
    public Set<Action> requiredActions(JsonNode arguments) {
        Objects.requireNonNull(arguments, "arguments");
        return Set.of(EntityActions.create(entityType(arguments)));
    }

    @Override
    public long revisionOf(CreateEntities.Result result) {
        return Objects.requireNonNull(result, "result").revision().value();
    }

    static EntityType<?> entityType(JsonNode arguments) {
        return EntityActions.parse(text(arguments, "entityType"));
    }

    static List<String> names(JsonNode arguments) {
        JsonNode node = arguments.path("names");
        if (!node.isArray()) {
            throw new IllegalArgumentException("names must be an array");
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : node) {
            if (item == null || item.isNull() || !item.isString()) {
                throw new IllegalArgumentException("names entries must be strings");
            }
            values.add(item.asString());
        }
        return List.copyOf(values);
    }

    static Optional<String> lang(JsonNode arguments) {
        JsonNode node = arguments.get("lang");
        if (node == null || node.isNull() || node.isMissingNode()) {
            return Optional.empty();
        }
        String text = node.asString();
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(text);
    }

    static Set<IRI> parents(JsonNode arguments) {
        JsonNode node = arguments.path("parents");
        if (node.isMissingNode() || node.isNull()) {
            return Set.of();
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException("parents must be an array");
        }
        Set<IRI> values = new LinkedHashSet<>();
        for (JsonNode item : node) {
            if (item == null || item.isNull() || !item.isString()) {
                throw new IllegalArgumentException("parents entries must be strings");
            }
            values.add(iri(item.asString()));
        }
        return Set.copyOf(values);
    }

    private static IRI iri(String raw) {
        IRI value;
        try {
            value = IRI.create(raw);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("parent IRI is invalid");
        }
        if (!value.isAbsolute()) {
            throw new IllegalArgumentException("parent IRI must be absolute");
        }
        return value;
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
