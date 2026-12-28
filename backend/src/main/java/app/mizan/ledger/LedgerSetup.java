package app.mizan.ledger;

import java.util.UUID;

/**
 * Installs an entity's books (used by the seed builder, and by entity creation in R2). Implemented in the build phase
 * (docs/spec/ledger.md 7, 8.6).
 */
public interface LedgerSetup {

    /**
     * Installs the chart of accounts of the entity's country pack (resource {@code ledger/chart-<pack>.json}), the
     * OPENING period (first day of the month of {@code opening_period_end} .. {@code opening_period_end}) and the
     * monthly REGULAR periods from the cut-over month through the month of the business date. Idempotent: existing
     * accounts (by code) and periods (by code) are kept. Requires the entity in scope; audited as
     * {@code ledger.entity_installed}.
     */
    void installEntity(UUID entityId);
}
