package app.mizan.reporting;

import java.time.LocalDate;
import java.util.List;

/**
 * {@code GET /api/reports/reconciliation-status}: auto-match rate by source and strategy, unmatched bank lines by
 * business-day age, and the review queue.
 */
public record ReconciliationStatus(LocalDate asOfDate, String currency, List<ReconciliationStatusRow> rows,
        List<AgingBucket> leftovers, ReconciliationReviewQueue reviewQueue) {

    public ReconciliationStatus {
        rows = List.copyOf(rows);
        leftovers = List.copyOf(leftovers);
    }
}
