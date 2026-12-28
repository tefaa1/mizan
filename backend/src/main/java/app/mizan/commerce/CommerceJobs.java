package app.mizan.commerce;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The commerce module's internal job types (docs/spec/commerce.md 12). Both take the payload {@code {"entityId": uuid}}
 * ({@link #payload}) and run with the tenant and all of its entities bound. Seed builders and the go-live enqueue them
 * through {@code JobQueue.enqueueOnce(type, dedupeKey, payload)}.
 */
public final class CommerceJobs {

    /**
     * Imports the open orders of every {@link StoreOrderSource} as reference-only orders (go-live backfill). Idempotent:
     * a rerun reports the orders as already present.
     */
    public static final String BACKFILL = "commerce.backfill";

    /**
     * Submits final shipments whose sequence gap is older than the grace period and retries blocked postings
     * (docs/spec/commerce.md 8.4). Commerce's clock listener enqueues it with the dedupe key
     * {@code entityId + ":" + newBusinessDate}.
     */
    public static final String SWEEP_SHIPMENTS = "commerce.sweep-shipments";

    private CommerceJobs() {
    }

    /** The payload of both jobs. */
    public static Map<String, Object> payload(UUID entityId) {
        return Map.of("entityId", Objects.requireNonNull(entityId, "entityId").toString());
    }
}
