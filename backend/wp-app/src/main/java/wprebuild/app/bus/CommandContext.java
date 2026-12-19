package wprebuild.app.bus;

import java.util.Objects;
import wprebuild.kernel.id.UserId;

/** The caller already authenticated by the web layer (ADR-007). */
public record CommandContext(UserId user, CommandOrigin origin) {

    public CommandContext {
        Objects.requireNonNull(user, "user");
        Objects.requireNonNull(origin, "origin");
    }

    public CommandContext(UserId user) {
        this(user, CommandOrigin.Direct.INSTANCE);
    }
}
