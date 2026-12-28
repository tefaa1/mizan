package app.mizan.reporting;

import java.util.List;
import java.util.UUID;

/** One provider of the cash-at-courier aging; {@code buckets} has the report's keys in the report's order. */
public record AgingProviderRow(UUID providerPartyId, String providerCode, String providerName, long totalMinor,
        long count, List<AgingBucket> buckets) {

    public AgingProviderRow {
        buckets = List.copyOf(buckets);
    }
}
