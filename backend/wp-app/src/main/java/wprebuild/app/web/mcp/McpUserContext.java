package wprebuild.app.web.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import wprebuild.app.access.ApiKeyScope;
import wprebuild.app.web.security.ApiKeyAuthenticationFilter;
import wprebuild.kernel.id.UserId;

/**
 * Per-request MCP transport context. The extractor runs on the servlet request thread after API-key
 * authentication; tool handlers must read the user from this context, not from {@link SecurityContextHolder}.
 */
public final class McpUserContext {

    static final String USER_ID_KEY = "wp.userId";

    static final String KEY_ID_KEY = "wp.keyId";

    static final String SCOPE_KEY = "wp.scope";

    private McpUserContext() {}

    static McpTransportContext extract(HttpServletRequest request) {
        Objects.requireNonNull(request, "request");
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || authentication.getPrincipal() == null) {
            throw new IllegalStateException("MCP request is not authenticated");
        }
        String principal = authentication.getName();
        if (principal == null || principal.isBlank()) {
            throw new IllegalStateException("MCP authentication has no user id");
        }
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(USER_ID_KEY, new UserId(principal));
        ApiKeyAuthenticationFilter.keyId(authentication).ifPresent(keyId -> values.put(KEY_ID_KEY, keyId));
        ApiKeyAuthenticationFilter.scope(authentication).ifPresent(scope -> values.put(SCOPE_KEY, scope));
        return McpTransportContext.create(values);
    }

    static UserId requireUser(McpTransportContext context) {
        Objects.requireNonNull(context, "transport context");
        Object value = context.get(USER_ID_KEY);
        if (value instanceof UserId userId) {
            return userId;
        }
        throw new IllegalStateException("MCP transport context has no user id");
    }

    static UUID requireKeyId(McpTransportContext context) {
        Objects.requireNonNull(context, "transport context");
        Object value = context.get(KEY_ID_KEY);
        if (value instanceof UUID keyId) {
            return keyId;
        }
        throw new IllegalStateException("MCP transport context has no API key id");
    }

    static ApiKeyScope requireScope(McpTransportContext context) {
        Objects.requireNonNull(context, "transport context");
        Object value = context.get(SCOPE_KEY);
        if (value instanceof ApiKeyScope scope) {
            return scope;
        }
        throw new IllegalStateException("MCP transport context has no API key scope");
    }
}
