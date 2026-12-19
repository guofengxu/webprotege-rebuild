package wprebuild.app.web.mcp;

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
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Caps {@code /mcp} request bodies (→ 413) before Spring Security or the MCP SDK reads them.
 *
 * <p>GateGuard facts: registered by {@code McpServerConfiguration}; tested by
 * {@code McpRequestSizeFilterTest}; Glob found none; no data files; user asked 完成任务卡 P8-05.
 */
final class McpRequestSizeFilter extends OncePerRequestFilter {

    private final int maxBytes;

    McpRequestSizeFilter(McpProperties properties) {
        this.maxBytes = Objects.requireNonNull(properties, "properties").maxRequestBytes();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long contentLength = request.getContentLengthLong();
        if (contentLength > maxBytes) {
            writeTooLarge(request, response);
            return;
        }
        HttpServletRequest downstream = request;
        try {
            if (contentLength < 0) {
                downstream = new CachedBodyRequest(request, readLimited(request.getInputStream(), maxBytes));
            } else {
                downstream = new LimitedBodyRequest(request, maxBytes);
            }
            chain.doFilter(downstream, response);
        } catch (IOException | ServletException | RuntimeException ex) {
            if (causedByPayloadTooLarge(ex) && !response.isCommitted()) {
                writeTooLarge(request, response);
                return;
            }
            throw ex;
        }
    }

    private static byte[] readLimited(ServletInputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try (ServletInputStream limited = new LimitingServletInputStream(in, maxBytes)) {
            int n;
            while ((n = limited.read(buf)) != -1) {
                captured.write(buf, 0, n);
            }
        }
        return captured.toByteArray();
    }

    private static boolean causedByPayloadTooLarge(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof PayloadTooLargeException) {
                return true;
            }
        }
        return false;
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

    private static final class CachedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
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

    private static final class LimitedBodyRequest extends HttpServletRequestWrapper {

        private final int maxBytes;
        private ServletInputStream limited;

        LimitedBodyRequest(HttpServletRequest request, int maxBytes) {
            super(request);
            this.maxBytes = maxBytes;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (limited == null) {
                limited = new LimitingServletInputStream(super.getInputStream(), maxBytes);
            }
            return limited;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            String encoding = getCharacterEncoding();
            Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }
    }

    private static final class LimitingServletInputStream extends ServletInputStream {

        private final ServletInputStream delegate;
        private final int maxBytes;
        private long readBytes;

        LimitingServletInputStream(ServletInputStream delegate, int maxBytes) {
            this.delegate = delegate;
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            int value = delegate.read();
            if (value != -1) {
                count(1);
            }
            return value;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            long remaining = (long) maxBytes - readBytes + 1;
            if (remaining <= 0) {
                throw new PayloadTooLargeException();
            }
            int capped = (int) Math.min(len, remaining);
            int n = delegate.read(b, off, capped);
            if (n > 0) {
                count(n);
            }
            return n;
        }

        private void count(int n) throws IOException {
            readBytes += n;
            if (readBytes > maxBytes) {
                throw new PayloadTooLargeException();
            }
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }

        @Override
        public boolean isFinished() {
            return delegate.isFinished();
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            delegate.setReadListener(readListener);
        }
    }

    private static final class PayloadTooLargeException extends IOException {

        private PayloadTooLargeException() {
            super("request body exceeds max-request-bytes");
        }
    }
}
