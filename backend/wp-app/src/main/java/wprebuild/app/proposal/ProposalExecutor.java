package wprebuild.app.proposal;

import java.util.Set;
import tools.jackson.databind.JsonNode;
import wprebuild.app.access.Action;
import wprebuild.app.bus.Command;
import wprebuild.kernel.id.ProjectId;

/**
 * Maps a stored proposal back to the original command. Implementations live in {@code web} and must
 * not inject {@link wprebuild.app.bus.CommandBus}.
 */
public interface ProposalExecutor<R> {

    String tool();

    Command<R> toCommand(ProjectId project, JsonNode arguments);

    Set<Action> requiredActions(JsonNode arguments);

    long revisionOf(R result);
}
