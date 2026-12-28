package app.mizan.reporting;

import java.time.LocalDate;
import java.util.List;

/**
 * {@code GET /api/reports/cash-at-courier-aging}: open Cash-at-courier items by business-day age of their opening
 * date. {@code totalMinor} equals the cockpit's {@code cash-at-couriers} tile.
 */
public record CashAtCourierAging(LocalDate asOfDate, String currency, long totalMinor, long count,
        List<AgingBucket> buckets, List<AgingProviderRow> providers) {

    public CashAtCourierAging {
        buckets = List.copyOf(buckets);
        providers = List.copyOf(providers);
    }
}
