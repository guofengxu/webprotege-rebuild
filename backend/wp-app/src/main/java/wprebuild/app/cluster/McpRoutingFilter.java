package wprebuild.app.cluster;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.kernel.id.ProjectId;

/**
 * Buffers {@code POST /mcp} and forwards {@code tools/call} to the project holder (ADR-017 §2).
 *
 * <p>GateGuard facts: ClusterConfig registers this filter; McpRoutingFilterTest;
 * tasks/P10/P10-04-mcp-request-routing.md line 27; Glob found no McpRoutingFilter;
 * no data files; user asked {@code 完成任务卡 P10-04}.
 */
public final class McpRoutingFilter extends OncePerRequestFilter {

    private static final String MCP = "/mcp";

    private final ClusterDirectory directory;
    private final ProjectOwnership ownership;
    private final OwnerForwarder forwarder;
    private final ClusterMeters meters;
    private final JsonMapper json;
    private final int maxBytes;

    public McpRoutingFilter(
            ClusterDirectory directory,
            ProjectOwnership ownership,
            OwnerForwarder forwarder,
            ClusterMeters meters,
            JsonMapper json,
            int maxBytes) {
        this.directory = Objects.requireNonNull(directory, "directory");
        this.ownership = Objects.requireNonNull(ownership, "ownership");
        this.forwarder = Objects.requireNonNull(forwarder, "forwarder");
        this.meters = Objects.requireNonNull(meters, "meters");
        this.json = Objects.requireNonNull(json, "json");
        if (maxBytes < 1) {
            throw new IllegalArgumentException("wp.mcp.max-request-bytes must be at least 1");
        }
        this.maxBytes = maxBytes;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!mcpPost(request)) {
            chain.doFilter(request, response);
            return;
        }
        byte[] body;
        try {
            body = readLimited(request, maxBytes);
        } catch (PayloadTooLargeException tooLarge) {
            writeTooLarge(request, response);
            return;
        }
        Optional<ProjectId> projectId = routeProjectId(body);
        if (projectId.isEmpty()) {
            chain.doFilter(new ReplayableBodyRequest(request, body), response);
            return;
        }
        if (ownership.heldEpoch(projectId.get()).isPresent()) {
            chain.doFilter(new ReplayableBodyRequest(request, body), response);
            return;
        }
        if (request.getHeader(OwnerForwarder.HOP_HEADER) != null) {
            chain.doFilter(new ReplayableBodyRequest(request, body), response);
            return;
        }
        Optional<ClusterDirectory.Holder> target = directory.forwardTarget(projectId.get());
        if (target.isPresent()) {
            forwarder.forward(request, response, target.get(), projectId.get(), body);
            return;
        }
        chain.doFilter(new ReplayableBodyRequest(request, body), response);
    }

    private Optional<ProjectId> routeProjectId(byte[] body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JacksonException failed) {
            meters.mcpUnrouted("parse_error");
            return Optional.empty();
        }
        if (root == null || root.isMissingNode() || root.isNull()) {
            meters.mcpUnrouted("parse_error");
            return Optional.empty();
        }
        if (root.isArray()) {
            meters.mcpUnrouted("batch");
            return Optional.empty();
        }
        if (!root.isObject()) {
            meters.mcpUnrouted("parse_error");
            return Optional.empty();
        }
        if (!root.has("id")) {
            meters.mcpUnrouted("notification");
            return Optional.empty();
        }
        JsonNode method = root.get("method");
        if (method == null || !method.isString() || !"tools/call".equals(method.asString())) {
            meters.mcpUnrouted("method");
            return Optional.empty();
        }
        JsonNode project = root.path("params").path("arguments").path("projectId");
        if (!project.isString()) {
            meters.mcpUnrouted("no_project");
            return Optional.empty();
        }
        try {
            return Optional.of(ProjectId.of(project.asString()));
        } catch (IllegalArgumentException invalid) {
            meters.mcpUnrouted("no_project");
            return Optional.empty();
        }
    }

    private static boolean mcpPost(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return false;
        }
        String uri = path(request);
        return MCP.equals(uri) || uri.startsWith(MCP + "/");
    }

    private static String path(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return "/";
        }
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && uri.startsWith(context)) {
            uri = uri.substring(context.length());
            if (uri.isEmpty()) {
                uri = "/";
            }
        }
        return uri;
    }

    private static byte[] readLimited(HttpServletRequest request, int maxBytes) throws IOException {
        long declared = request.getContentLengthLong();
        if (declared > maxBytes) {
            throw new PayloadTooLargeException();
        }
        ByteArrayOutputStream captured = new ByteArrayOutputStream(declared > 0 ? (int) declared : 256);
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        try (ServletInputStream in = request.getInputStream()) {
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new PayloadTooLargeException();
                }
                captured.write(buf, 0, n);
            }
        }
        return captured.toByteArray();
    }

    private static void writeTooLarge(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            request.getInputStream().close();
        } catch (IOException ignored) {
            // 413 still wins if the client body cannot be abandoned cleanly.
        }
        response.resetBuffer();
        response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        response.setHeader("Connection", "close");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"code\":\"PAYLOAD_TOO_LARGE\"}");
    }

    static final class ReplayableBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        ReplayableBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            return new ByteArrayServletInputStream(body);
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }

    private static final class ByteArrayServletInputStream extends ServletInputStream {

        private final ByteArrayInputStream in;

        ByteArrayServletInputStream(byte[] body) {
            this.in = new ByteArrayInputStream(body);
        }

        @Override
        public int read() {
            return in.read();
        }

        @Override
        public int read(byte[] b, int off, int len) {
            return in.read(b, off, len);
        }

        @Override
        public boolean isFinished() {
            return in.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class PayloadTooLargeException extends IOException {

        private PayloadTooLargeException() {
            super("request body exceeds max-request-bytes");
        }
    }
}
