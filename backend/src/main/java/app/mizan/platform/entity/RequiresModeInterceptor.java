package app.mizan.platform.entity;

import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Enforces {@link RequiresMode} (SPEC 2.8): an endpoint of a module the current entity does not run answers 404
 * {@code not_found}, exactly as a route that does not exist, so a FINANCE_OPS entity never sees the BOOKS-only API.
 * The method's annotation wins over the controller's.
 */
class RequiresModeInterceptor implements HandlerInterceptor {

    private final EntityContext entityContext;

    RequiresModeInterceptor(EntityContext entityContext) {
        this.entityContext = entityContext;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        RequiresMode required = AnnotatedElementUtils.findMergedAnnotation(method.getMethod(), RequiresMode.class);
        if (required == null) {
            required = AnnotatedElementUtils.findMergedAnnotation(method.getBeanType(), RequiresMode.class);
        }
        if (required == null) {
            return true;
        }
        if (TenantContext.current().isEmpty() || mode() != required.value()) {
            throw notFound();
        }
        return true;
    }

    /** The current entity's mode; null when there is no current entity (no scope, unknown entity). */
    private EntityMode mode() {
        try {
            return entityContext.requireEntity().mode();
        } catch (DomainException e) {
            return null;
        }
    }

    static DomainException notFound() {
        return new DomainException("not_found", "There is no such endpoint.", HttpStatus.NOT_FOUND);
    }
}
