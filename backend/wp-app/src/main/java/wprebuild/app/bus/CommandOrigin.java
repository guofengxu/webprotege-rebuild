package wprebuild.app.bus;

import java.util.Objects;
import java.util.UUID;
import wprebuild.kernel.id.UserId;

/**
 * Where a command came from. Carries audit information only; it is not used for authorization
 * (ADR-015).
 */
public sealed interface CommandOrigin permits CommandOrigin.Direct, CommandOrigin.McpProposal {

    String descriptionSuffix();

    /** Interactive or REST callers. */
    final class Direct implements CommandOrigin {

        public static final Direct INSTANCE = new Direct();

        private Direct() {}

        @Override
        public String descriptionSuffix() {
            return "";
        }
    }

    record McpProposal(UUID proposalId, UserId proposer) implements CommandOrigin {

        public McpProposal {
            Objects.requireNonNull(proposalId, "proposal id");
            Objects.requireNonNull(proposer, "proposer");
        }

        @Override
        public String descriptionSuffix() {
            return " [MCP proposal " + proposalId + "]";
        }
    }
}
