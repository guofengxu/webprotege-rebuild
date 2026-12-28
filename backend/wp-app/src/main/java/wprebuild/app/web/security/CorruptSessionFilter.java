package wprebuild.app.web.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.OptionalDataException;
import java.io.StreamCorruptedException;
import java.util.Collections;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.convert.ConversionFailedException;
import org.springframework.core.serializer.support.SerializationFailedException;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.web.ApiProblems;

/**
 * Treats a JDBC session whose attributes cannot be deserialized as missing: drop the row and, for
 * {@code /api/**}, return 401 instead of 500 (P10-05 / ADR-017 §3). Other paths continue without a
 * session so the SPA and OIDC redirects still load after an upgrade.
 *
 * <p>Spring Session 4.1 deserializes lazily in {@code JdbcIndexedSessionRepository} when
 * {@code getAttribute} runs, so {@code findById} itself does not fail. This filter preloads every
 * attribute immediately after {@code SessionRepositoryFilter}.
 *
 * <p>Callers: {@code SecurityConfig#corruptSessionFilter}. Unique servlet filter for corrupt JDBC
 * attributes. User instruction: 完成 P10-05.
 */
public class CorruptSessionFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(CorruptSessionFilter.class);

    private final JsonMapper json;

    public CorruptSessionFilter(JsonMapper json) {
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpSession session = request.getSession(false);
        if (session != null) {
            try {
                preload(session);
            } catch (RuntimeException ex) {
                if (!deserializationFailure(ex)) {
                    throw ex;
                }
                discard(session, request, response, ex);
                if (apiRequest(request) || response.isCommitted()) {
                    return;
                }
            }
        }
        chain.doFilter(request, response);
    }

    private static void preload(HttpSession session) {
        for (String name : Collections.list(session.getAttributeNames())) {
            session.getAttribute(name);
        }
    }

    private void discard(HttpSession session, HttpServletRequest request, HttpServletResponse response, Exception ex)
            throws IOException {
        String sessionId = sessionId(session, request);
        log.warn("discarding session {} after attribute deserialization failed", sessionId, ex);
        if (session != null) {
            try {
                session.invalidate();
            } catch (IllegalStateException ignored) {
                // Already invalidated while reading the corrupt attribute.
            }
        }
        if (response.isCommitted()) {
            return;
        }
        if (apiRequest(request)) {
            ApiProblems.write(response, ApiProblems.authenticationRequired(), json);
        }
    }

    private static boolean apiRequest(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null && uri.startsWith("/api/");
    }

    private static String sessionId(HttpSession session, HttpServletRequest request) {
        if (session != null) {
            try {
                return session.getId();
            } catch (IllegalStateException ignored) {
                // Fall through to the cookie id.
            }
        }
        return request.getRequestedSessionId();
    }

    static boolean deserializationFailure(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof SerializationFailedException
                    || current instanceof ConversionFailedException
                    || current instanceof InvalidClassException
                    || current instanceof StreamCorruptedException
                    || current instanceof ClassNotFoundException
                    || current instanceof OptionalDataException) {
                return true;
            }
        }
        return false;
    }
}
