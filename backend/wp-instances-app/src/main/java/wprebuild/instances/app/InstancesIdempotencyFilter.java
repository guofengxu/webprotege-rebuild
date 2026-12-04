package wprebuild.instances.app;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Optional {@code Idempotency-Key} on {@code POST /api/v1/projects/{id}/batch} (P6-64).
 *
 * <p>Keys are isolated by API key id. The key is claimed (insert) before the batch runs. Same key
 * and SHA-256 of URI + raw body replays the first response; same key and a different fingerprint,
 * or an in-flight claim, → 409. Missing header is a no-op (P6-59). 5xx is not stored. Rows older
 * than {@code wp.instances.idempotency-ttl} are deleted lazily before claim.
 *
 * <p>Runs after API-key authentication ({@code @Order(0)} vs Security's {@code -100}) so the
 * principal is the key UUID. Does not log the header value.
 */
@Component
@Order(0)
class InstancesIdempotencyFilter extends OncePerRequestFilter {

    static final String HEADER = "Idempotency-Key";
    static final int MAX_KEY_LENGTH = 256;

    private final JdbcIdempotencyKeyRepository keys;
    private final InstancesProperties properties;
    private final Clock clock;

    InstancesIdempotencyFilter(JdbcIdempotencyKeyRepository keys, InstancesProperties properties) {
        this.keys = Objects.requireNonNull(keys, "keys");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Clock.systemUTC();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        return !batchPath(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String rawKey = request.getHeader(HEADER);
        if (rawKey == null || rawKey.isBlank()) {
            chain.doFilter(request, response);
            return;
        }
        String idemKey = rawKey.strip();
        if (idemKey.length() > MAX_KEY_LENGTH || !isPrintable(idemKey)) {
            writeJson(response, 400, "{\"error\":\"Idempotency-Key must be 1 to 256 printable characters\"}");
            return;
        }
        Optional<UUID> apiKeyId = authenticatedKeyId();
        if (apiKeyId.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        byte[] body = request.getInputStream().readAllBytes();
        String requestHash = sha256Hex(request.getRequestURI(), body);
        HttpServletRequest replayable = new CachedBodyRequest(request, body);
        UUID keyId = apiKeyId.get();

        keys.deleteExpired(clock.instant().minus(properties.idempotencyTtl()));
        int reserved = keys.tryReserve(keyId, idemKey, requestHash, clock.instant());
        if (reserved == 0) {
            Optional<JdbcIdempotencyKeyRepository.StoredResponse> existing = keys.find(keyId, idemKey);
            if (existing.isPresent()) {
                JdbcIdempotencyKeyRepository.StoredResponse stored = existing.get();
                if (!requestHash.equals(stored.requestHash())) {
                    writeJson(response, 409, "{\"error\":\"idempotency key reused with a different request\"}");
                    return;
                }
                if (stored.responseStatus() != 0) {
                    replay(response, stored);
                    return;
                }
            }
            writeJson(response, 409, "{\"error\":\"idempotency key is already in progress\"}");
            return;
        }

        ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(replayable, wrapped);
        } catch (IOException | ServletException | RuntimeException ex) {
            keys.delete(keyId, idemKey);
            throw ex;
        }
        try {
            int status = wrapped.getStatus();
            if (status >= 500) {
                keys.delete(keyId, idemKey);
            } else {
                keys.complete(keyId, idemKey, status, responseJson(wrapped.getContentAsByteArray()));
            }
        } finally {
            wrapped.copyBodyToResponse();
        }
    }

    private static Optional<UUID> authenticatedKeyId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return Optional.empty();
        }
        Object principal = authentication.getPrincipal();
        return principal instanceof UUID id ? Optional.of(id) : Optional.empty();
    }

    private static boolean batchPath(HttpServletRequest request) {
        String path = request.getServletPath();
        String info = request.getPathInfo();
        if (info != null) {
            path = path + info;
        }
        if (path == null) {
            return false;
        }
        int prefix = "/api/v1/projects/".length();
        if (!path.startsWith("/api/v1/projects/") || !path.endsWith("/batch")) {
            return false;
        }
        String middle = path.substring(prefix, path.length() - "/batch".length());
        return !middle.isEmpty() && middle.indexOf('/') < 0;
    }

    private static String sha256Hex(String requestUri, byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(requestUri.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(body);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required", ex);
        }
    }

    private static boolean isPrintable(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String responseJson(byte[] captured) {
        if (captured == null || captured.length == 0) {
            return null;
        }
        return new String(captured, StandardCharsets.UTF_8);
    }

    private static void replay(HttpServletResponse response, JdbcIdempotencyKeyRepository.StoredResponse stored)
            throws IOException {
        response.setStatus(stored.responseStatus());
        if (stored.responseBody() != null) {
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write(stored.responseBody());
        }
    }

    private static void writeJson(HttpServletResponse response, int status, String json) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(json);
    }

    private static final class CachedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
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
                    throw new UnsupportedOperationException("async not supported");
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
