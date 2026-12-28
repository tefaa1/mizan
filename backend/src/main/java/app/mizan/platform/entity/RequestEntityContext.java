package app.mizan.platform.entity;

import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * {@link EntityContext} of the current request: the {@code X-Mizan-Entity} header (an entity id inside the bound
 * {@link EntityScope}), else the tenant's primary entity when it is in scope, else the first entity of the scope.
 * Outside a web request (jobs, seed builders) only the last two apply.
 */
@Component
class RequestEntityContext implements EntityContext {

    private final LegalEntities entities;

    RequestEntityContext(LegalEntities entities) {
        this.entities = entities;
    }

    @Override
    public UUID requireEntityId() {
        TenantContext.require();
        List<UUID> scope = EntityScope.current();
        String header = header();
        if (header != null && !header.isBlank()) {
            UUID requested;
            try {
                requested = UUID.fromString(header.strip());
            } catch (IllegalArgumentException e) {
                throw DomainException.badRequest("invalid_entity", HEADER + " must be a legal entity id.");
            }
            if (!scope.contains(requested)) {
                throw outOfScope();
            }
            return requested;
        }
        if (scope.isEmpty()) {
            throw outOfScope();
        }
        UUID primary = entities.primary().id();
        return scope.contains(primary) ? primary : scope.getFirst();
    }

    @Override
    public LegalEntity requireEntity() {
        UUID id = requireEntityId();
        return entities.find(id).orElseThrow(() -> DomainException.notFound("Legal entity", id));
    }

    private static DomainException outOfScope() {
        return new DomainException("entity_out_of_scope", "You have no access to this legal entity.",
                HttpStatus.FORBIDDEN);
    }

    private static String header() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servlet) {
            return servlet.getRequest().getHeader(HEADER);
        }
        return null;
    }
}
