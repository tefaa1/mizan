package app.mizan.commerce;

import java.util.List;
import java.util.UUID;

/**
 * The cut-over backfill: imports orders dated before the entity's cut-over date together with their final shipment, as
 * reference-only rows (SPEC 5.3). They never post; their AWBs let statements and the go-live open items
 * ({@code SHIPMENT:{awb}}) resolve to known shipments, so a pre-go-live AWB is never an UNKNOWN_SHIPMENT. The seed builder
 * feeds {@code backfill-orders.jsonl} (docs/spec/generator.md 5.3) through it.
 *
 * <p>Needs a bound tenant with the entity in scope; joins the caller's transaction. Idempotent: an order whose store id
 * (or a shipment whose AWB) is already present is skipped. Contract only in the contracts phase.
 */
public interface ReferenceOrderBackfill {

    /**
     * Imports the records for one legal entity. A record whose order is dated on or after the entity's cut-over date,
     * or that does not parse, is rejected (listed in the result, nothing of it written); the others are written.
     * Audited once as {@code commerce.backfill_imported} with the counts.
     */
    BackfillResult importReferenceOrders(UUID entityId, List<BackfillRecord> records);
}
