package app.mizan.platform.entity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The legal entities of the current tenant. Reads join the caller's transaction or open a read-only one; the tenant
 * must be bound.
 */
public interface LegalEntities {

    /** The entity, if it belongs to the current tenant. */
    Optional<LegalEntity> find(UUID id);

    /**
     * The tenant's primary entity ({@code tenant.primary_entity_id}), the default of every request without an
     * {@code X-Mizan-Entity} header.
     *
     * @throws app.mizan.platform.web.DomainException 409 {@code no_primary_entity} when the tenant has none
     */
    LegalEntity primary();

    /** Every entity of the current tenant, by code. */
    List<LegalEntity> list();

    /**
     * Moves the entity's go-live state from {@code expected} to {@code next} (compare-and-set, version bumped) and
     * records {@code entity.golive_state_changed} in the audit trail, in the caller's transaction.
     *
     * @return the updated entity
     * @throws app.mizan.platform.web.DomainException 403 {@code entity_out_of_scope} when the entity is outside the
     *         bound entity scope, 404 {@code not_found} for an unknown entity, 409 {@code golive_state_changed} when
     *         the entity is no longer in {@code expected}
     */
    LegalEntity setGoLiveState(UUID id, GoLiveState expected, GoLiveState next);
}
