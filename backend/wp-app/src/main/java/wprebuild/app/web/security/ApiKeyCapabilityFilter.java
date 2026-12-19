package wprebuild.app.web.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.web.ApiProblems;

/**
 * Narrows what an API key may do on {@code /api/**}. Proposal mutation endpoints reject every key;
 * other unsafe methods require {@code FULL}. Session and bearer authentication are unchanged.
 */
public class ApiKeyCapabilityFilter extends OncePerRequestFilter {

    public static final String API_KEY_NOT_ALLOWED = "API_KEY_NOT_ALLOWED";

    public static final String API_KEY_SCOPE = "API_KEY_SCOPE";

    private static final Set<String> UNSAFE_METHODS =
            Set.of(HttpMethod.POST.name(), HttpMethod.PUT.name(), HttpMethod.PATCH.name(), HttpMethod.DELETE.name());

    private static final PathPatternRequestMatcher PROPOSALS =
            PathPatternRequestMatcher.pathPattern("/api/projects/*/proposals/**");

    private final JsonMapper json;

    public ApiKeyCapabilityFilter(JsonMapper json) {
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!ApiKeyAuthenticationFilter.isApiKeyAuthentication(authentication)
                || !UNSAFE_METHODS.contains(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        if (PROPOSALS.matches(request)) {
            write(response, API_KEY_NOT_ALLOWED, "API keys cannot call proposal endpoints");
            return;
        }
        if (!ApiKeyAuthenticationFilter.scope(authentication)
                .map(scope -> scope.allowsUnsafeRest())
                .orElse(false)) {
            write(response, API_KEY_SCOPE, "API key scope does not allow this method");
            return;
        }
        chain.doFilter(request, response);
    }

    private void write(HttpServletResponse response, String code, String detail) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, detail);
        problem.setProperty("code", code);
        ApiProblems.write(response, problem, json);
    }
}
