package io.forgetdm.ai.requirement.connector;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.net.URLDecoder;

/** Bounds connector JSON before Jackson can buffer an unbounded content-length or chunked body. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequirementConnectorRequestSizeFilter extends OncePerRequestFilter {
    static final long MAX_REQUEST_BYTES = 4_000_000L;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String method = request.getMethod();
        return !requirementPath(request)
                || !("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        long declared = request.getContentLengthLong();
        if (declared > MAX_REQUEST_BYTES) {
            reject(response); return;
        }
        try {
            chain.doFilter(new BoundedRequest(request, MAX_REQUEST_BYTES), response);
        } catch (IOException exception) {
            if (!response.isCommitted() && "Connector JSON request exceeded its byte limit".equals(exception.getMessage())) {
                response.reset(); reject(response); return;
            }
            throw exception;
        }
    }

    private static boolean requirementPath(HttpServletRequest request) {
        String path = request.getServletPath();
        if (path == null || path.isBlank()) {
            path = request.getRequestURI();
            String context = request.getContextPath();
            if (path != null && context != null && !context.isEmpty() && path.startsWith(context))
                path = path.substring(context.length());
        }
        if (path == null) return false;
        try { path = URLDecoder.decode(path, StandardCharsets.UTF_8); }
        catch (IllegalArgumentException ignored) { return true; }
        return path.startsWith("/api/agent/requirements");
    }

    private static void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"Connector request body exceeds the bounded JSON limit.\"}");
    }

    private static final class BoundedRequest extends HttpServletRequestWrapper {
        private final long maximum;
        BoundedRequest(HttpServletRequest request, long maximum) { super(request); this.maximum = maximum; }
        @Override public ServletInputStream getInputStream() throws IOException {
            return new BoundedInput(super.getInputStream(), maximum);
        }
        @Override public BufferedReader getReader() throws IOException {
            return new BufferedReader(new InputStreamReader(getInputStream(),
                    getCharacterEncoding() == null ? StandardCharsets.UTF_8
                            : java.nio.charset.Charset.forName(getCharacterEncoding())));
        }
    }

    private static final class BoundedInput extends ServletInputStream {
        private final ServletInputStream delegate;
        private final long maximum;
        private long count;
        BoundedInput(ServletInputStream delegate, long maximum) {
            this.delegate = delegate; this.maximum = maximum;
        }
        @Override public int read() throws IOException {
            int value = delegate.read();
            if (value >= 0) add(1); return value;
        }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int read = delegate.read(bytes, offset, length);
            if (read > 0) add(read); return read;
        }
        private void add(int amount) throws IOException {
            count += amount;
            if (count > maximum) throw new IOException("Connector JSON request exceeded its byte limit");
        }
        @Override public boolean isFinished() { return delegate.isFinished(); }
        @Override public boolean isReady() { return delegate.isReady(); }
        @Override public void setReadListener(ReadListener listener) { delegate.setReadListener(listener); }
    }
}
