package wprebuild.app.cluster;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.web.filter.OncePerRequestFilter;
import wprebuild.kernel.id.ProjectId;

/**
 * Forwards project-scoped requests to the live holder. Queries only; never acquires a lease.
 *
 * <p>GateGuard facts: ClusterConfig registers this filter; ProjectRoutingFilterTest;
 * tasks/P10/P10-03-project-request-forwarding.md line 27; Glob found no ProjectRoutingFilter;
 * no data files; user asked {@code 完成 P10-03}.
 */
public final class ProjectRoutingFilter extends OncePerRequestFilter {

    private static final Pattern PROJECTS = Pattern.compile("^/api/projects/([0-9a-fA-F-]{36})(/|$)");

    private static final Pattern ADMIN = Pattern.compile("^/api/admin/projections/([0-9a-fA-F-]{36})(/|$)");

    private final ClusterDirectory directory;
    private final ProjectOwnership ownership;
    private final OwnerForwarder forwarder;

    public ProjectRoutingFilter(ClusterDirectory directory, ProjectOwnership ownership, OwnerForwarder forwarder) {
        this.directory = Objects.requireNonNull(directory, "directory");
        this.ownership = Objects.requireNonNull(ownership, "ownership");
        this.forwarder = Objects.requireNonNull(forwarder, "forwarder");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<ProjectId> projectId = projectId(request);
        if (projectId.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        if (ownership.heldEpoch(projectId.get()).isPresent()) {
            chain.doFilter(request, response);
            return;
        }
        if (request.getHeader(OwnerForwarder.HOP_HEADER) != null) {
            chain.doFilter(request, response);
            return;
        }
        Optional<ClusterDirectory.Holder> target = directory.forwardTarget(projectId.get());
        if (target.isPresent()) {
            forwarder.forward(request, response, target.get(), projectId.get());
            return;
        }
        chain.doFilter(request, response);
    }

    private static Optional<ProjectId> projectId(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return Optional.empty();
        }
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && uri.startsWith(context)) {
            uri = uri.substring(context.length());
            if (uri.isEmpty()) {
                uri = "/";
            }
        }
        Matcher projects = PROJECTS.matcher(uri);
        if (projects.lookingAt()) {
            return parse(projects.group(1));
        }
        Matcher admin = ADMIN.matcher(uri);
        if (admin.lookingAt()) {
            return parse(admin.group(1));
        }
        return Optional.empty();
    }

    private static Optional<ProjectId> parse(String raw) {
        try {
            return Optional.of(ProjectId.of(raw));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
