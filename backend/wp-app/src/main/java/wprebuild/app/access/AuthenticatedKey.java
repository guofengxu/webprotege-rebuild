package wprebuild.app.access;

import java.util.Objects;
import java.util.UUID;
import wprebuild.kernel.id.UserId;

/** A stored API key that matched a presented secret. Does not include the digest or plaintext. */
public record AuthenticatedKey(UUID keyId, UserId userId, ApiKeyScope scope) {

    public AuthenticatedKey {
        Objects.requireNonNull(keyId, "key id");
        Objects.requireNonNull(userId, "user id");
        Objects.requireNonNull(scope, "scope");
    }
}
