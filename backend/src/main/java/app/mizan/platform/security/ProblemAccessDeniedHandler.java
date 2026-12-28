package app.mizan.platform.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;

/**
 * 403 as problem+json. Codes: {@code csrf_invalid} (state-changing request without a matching X-XSRF-TOKEN header) and
 * {@code forbidden} (missing permission on a URL rule; {@code @PreAuthorize} denials inside controllers are rendered by
 * the platform's {@code @RestControllerAdvice}).
 */
final class ProblemAccessDeniedHandler implements AccessDeniedHandler {

    private final SecurityProblemWriter problems;

    ProblemAccessDeniedHandler(SecurityProblemWriter problems) {
        this.problems = problems;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException exception)
            throws IOException {
        if (exception instanceof CsrfException) {
            problems.write(request, response, HttpStatus.FORBIDDEN, "csrf_invalid",
                    "Missing or invalid CSRF token: send the value of the XSRF-TOKEN cookie in the X-XSRF-TOKEN header.");
        } else {
            problems.write(request, response, HttpStatus.FORBIDDEN, "forbidden",
                    "You do not have permission to do this.");
        }
    }
}
