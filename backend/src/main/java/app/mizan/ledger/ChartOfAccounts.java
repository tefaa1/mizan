package app.mizan.ledger;

import java.util.UUID;

/**
 * Installs the merged chart of a country pack ({@code ledger/chart-<pack>.json}) on an entity (r2c 2.2): idempotent,
 * an account whose code or system key exists already is left untouched.
 */
public interface ChartOfAccounts {

    /** Returns how many accounts were created. */
    int install(UUID entityId, String countryPack);
}
