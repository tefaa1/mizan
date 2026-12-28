package app.mizan.commerce;

import java.util.List;

/**
 * Outcome of {@link ReferenceOrderBackfill#importReferenceOrders}.
 *
 * @param ordersImported    orders written
 * @param shipmentsImported shipments written
 * @param alreadyPresent    records skipped because the order or AWB already existed
 * @param rejected          one message per rejected record ({@code "#SB7001: ordered on or after cut-over"})
 */
public record BackfillResult(int ordersImported, int shipmentsImported, int alreadyPresent, List<String> rejected) {

    public BackfillResult {
        rejected = List.copyOf(rejected);
    }
}
