package app.mizan.commerce;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * SPI of the go-live backfill (PRODUCT 6, "a one-time cursor backfill of orders still open at cut-over"): a store's
 * orders placed before the entity's cut-over date, read page by page with an opaque cursor. Job
 * {@link CommerceJobs#BACKFILL} (and {@link CommerceSeedHooks#backfillFromSources}) pulls every bean of this type and
 * imports the records as reference-only orders through {@link ReferenceOrderBackfill}; nothing of them ever posts.
 *
 * <p>The seed module implements it from the generator's {@code backfill-orders.jsonl}; a real store connector would
 * implement it with the store's paged order API. Implementations are called with the tenant bound and the entity in
 * scope, inside the job's transaction, and must be deterministic for a given cursor (a retried page is imported again
 * and skipped as already present).
 */
public interface StoreOrderSource {

    /**
     * One page of records.
     *
     * @param records    Shopify-shaped orders with the final courier snapshot of their parcel ({@link BackfillRecord})
     * @param nextCursor the cursor of the next page; {@code null} on the last page
     */
    record Page(List<BackfillRecord> records, String nextCursor) {

        public Page {
            records = List.copyOf(Objects.requireNonNull(records, "records"));
        }

        /** The last page. */
        public static Page last(List<BackfillRecord> records) {
            return new Page(records, null);
        }
    }

    /** Short name of the source for logs and the audit trail, for example {@code "seed"} or {@code "shopify"}. */
    String name();

    /**
     * The orders of the entity placed before {@code cutOverDate}, after {@code cursor}.
     *
     * @param cursor {@code null} for the first page, else the {@code nextCursor} of the previous page
     * @param limit  the most records to return (at least 1)
     */
    Page openOrders(UUID entityId, LocalDate cutOverDate, String cursor, int limit);
}
