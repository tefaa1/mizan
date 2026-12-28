package app.mizan.platform.entity;

import java.util.UUID;

/**
 * The legal entity the current request works in: the {@value #HEADER} header when present (it must be inside the
 * session's entity scope), otherwise the tenant's primary entity. Services receive it explicitly; row-level security
 * ({@code entity_scope} policies) is the backstop. Outside a web request (jobs, seed builders) there is no header, so
 * it is the primary entity, which must be inside the bound scope.
 */
public interface EntityContext {

    /** Request header naming the entity a back-office request works in. */
    String HEADER = "X-Mizan-Entity";

    /**
     * The current entity's id.
     *
     * @throws app.mizan.platform.web.DomainException 400 {@code invalid_entity} for a malformed header, 403
     *         {@code entity_out_of_scope} for an entity outside the session's scope, 409 {@code no_primary_entity}
     *         when the tenant has no primary entity
     */
    UUID requireEntityId();

    /** Same as {@link #requireEntityId()} (the name SPEC 2.3 uses). */
    default UUID require() {
        return requireEntityId();
    }

    /** The current entity. */
    LegalEntity requireEntity();
}
