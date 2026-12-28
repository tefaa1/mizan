package app.mizan.ledger;

import java.util.UUID;

/**
 * Seed hooks of the ledger (docs/spec/ledger.md "Seed hooks"): lets the seed builder and tests post synchronously
 * what the jobs would post later. Runs in the caller's transaction with the tenant and its entities bound
 * ({@code EntityScope.runWithAll}); implemented by the ledger (bean {@code LedgerSeedHooksImpl}).
 */
public interface LedgerSeedHooks {

    /**
     * Posts every PENDING business event of the current tenant now (the posting worker's batches, in
     * {@code created_at} order), then numbers the journals of every entity it posted into.
     *
     * @return the number of events processed (POSTED or FAILED)
     */
    int postPendingNow();

    /** Numbers the unnumbered journals of the entity now (the numbering job); returns how many. */
    int numberJournalsNow(UUID entityId);

    /**
     * Creates a posting account without a system key, shaped like {@code likeCode} (type, side, parent, report line);
     * nothing happens when the code exists (r2a 4.1: 1140 and 2160 of the money accounts).
     */
    void addAccountLike(UUID entityId, String code, String nameEn, String nameAr, String likeCode);
}
