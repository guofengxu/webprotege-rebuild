package wprebuild.app.proposal;

import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/** Creates a pending change proposal. Requires {@code VIEW_PROJECT}. */
public record CreateChangeProposal(
        ProjectId projectId,
        String tool,
        JsonNode arguments,
        String summary,
        String description,
        long baseRevision,
        UUID apiKeyId)
        implements Command<ChangeProposal> {

    public CreateChangeProposal {
        Objects.requireNonNull(projectId, "project id");
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(arguments, "arguments");
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(apiKeyId, "api key id");
        if (tool.isBlank()) {
            throw new IllegalArgumentException("tool must not be blank");
        }
        if (baseRevision < 0) {
            throw new IllegalArgumentException("base revision must be at least 0");
        }
    }
}
