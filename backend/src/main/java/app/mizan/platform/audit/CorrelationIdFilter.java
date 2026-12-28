package app.mizan.platform.audit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives every request a correlation id: the caller's {@value Correlation#HEADER} when it is a UUID, otherwise a fresh
 * one. It is put into the logging MDC ({@value Correlation#MDC_KEY}), echoed as a response header and stored with every
 * audit event the request writes. Runs before the security filters, so even a 401 carries it.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class CorrelationIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id = correlationId(request.getHeader(Correlation.HEADER));
        response.setHeader(Correlation.HEADER, id);
        try (var inLogs = MDC.putCloseable(Correlation.MDC_KEY, id)) {
            chain.doFilter(request, response);
        }
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    private static String correlationId(String requested) {
        if (requested != null && requested.length() == 36) {
            try {
                return UUID.fromString(requested).toString();
            } catch (IllegalArgumentException e) {
                // not a UUID: never trust it into the logs
            }
        }
        return UUID.randomUUID().toString();
    }
}
