package app.mizan.commerce;

import java.util.UUID;

/**
 * What a seed builder (or the go-live) runs synchronously instead of waiting for commerce's jobs (docs/spec/commerce.md
 * "Seed hooks"). Needs a bound tenant with the entity in scope ({@code EntityScope.runWithAll}); joins the caller's
 * transaction.
 */
public interface CommerceSeedHooks {

    /**
     * Pulls every {@link StoreOrderSource} bean for the entity, page by page, and imports the records as reference-only
     * orders ({@link ReferenceOrderBackfill}). The body of job {@link CommerceJobs#BACKFILL}.
     *
     * @return the summed counts of every page; an entity without a cut-over date rejects every record
     */
    BackfillResult backfillFromSources(UUID entityId);

    /**
     * The sweep of docs/spec/commerce.md 8.4 for one entity: final shipments whose amounts are not frozen yet are priced
     * and their business event submitted when the courier sequence is complete, or when the gap is older than
     * {@code app.commerce.gap-grace-business-days} (audited as {@code commerce.posted_with_gap}); postings blocked by a
     * guard are retried. The body of job {@link CommerceJobs#SWEEP_SHIPMENTS}.
     *
     * @return the number of shipments whose amounts were frozen by this sweep
     */
    int sweepShipments(UUID entityId);
}
