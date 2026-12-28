package app.mizan.platform.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Prepares state-changing API requests that carry an {@code Idempotency-Key}: the body is read up front (so
 * {@link IdempotencyInterceptor} can fingerprint it) and the response is buffered (so the interceptor can store it for
 * replays). Multipart and form bodies are left to the container (their parts are fingerprinted from the parsed
 * request); bodies over {@link #MAX_CACHED_BODY} are passed through uncached, and the interceptor refuses them on
 * {@link Idempotent} endpoints. Requests without the header pass untouched.
 */
public class IdempotencyFilter extends OncePerRequestFilter {

    /** Header with the client's key. */
    public static final String HEADER = "Idempotency-Key";

    /** Bodies up to this size are cached (a JSON command is far smaller; files go as multipart). */
    static final int MAX_CACHED_BODY = 2 * 1024 * 1024;

    private static final Set<String> METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !METHODS.contains(request.getMethod().toUpperCase(Locale.ROOT))
                || request.getHeader(HEADER) == null
                || !request.getRequestURI().startsWith(request.getContextPath() + "/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpServletRequest effectiveRequest = request;
        if (!isMultipartOrForm(request) && request.getContentLengthLong() <= MAX_CACHED_BODY) {
            InputStream in = request.getInputStream();
            byte[] head = in.readNBytes(MAX_CACHED_BODY + 1);
            effectiveRequest = head.length <= MAX_CACHED_BODY
                    ? new CachedBodyRequest(request, head)
                    : new CachedBodyRequest(request, head, in);
        }
        ContentCachingResponseWrapper bufferedResponse = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(effectiveRequest, bufferedResponse);
        } finally {
            bufferedResponse.copyBodyToResponse();
        }
    }

    private static boolean isMultipartOrForm(HttpServletRequest request) {
        String contentType = request.getContentType();
        if (contentType == null) {
            return false;
        }
        String lower = contentType.toLowerCase(Locale.ROOT);
        return lower.startsWith("multipart/") || lower.startsWith(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
    }
}
