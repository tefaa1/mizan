package app.mizan.profitability.internal;

import app.mizan.profitability.internal.MarginModel.AdShare;
import app.mizan.profitability.internal.MarginModel.Source;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Ad-spend allocation of one channel x day (docs/spec/r2c.md 5.2): equal shares by largest remainder over the day's
 * orders in order-number order; the share is negative (a cost).
 */
final class AdSpendAllocator {

    private AdSpendAllocator() {
    }

    /** Shares of {@code totalSpend} (positive) per order, in the given order (already sorted by order number). */
    static long[] shares(long totalSpend, int orders) {
        return MarginService.equalShares(-totalSpend, orders);
    }

    static AdShare shareOf(UUID orderId, long totalSpend, List<UUID> dayOrders, List<Source> spendLines) {
        int index = dayOrders.indexOf(orderId);
        if (index < 0 || dayOrders.isEmpty()) {
            return AdShare.NONE;
        }
        long share = shares(totalSpend, dayOrders.size())[index];
        long[] perLine = app.mizan.platform.money.Allocation.largestRemainder(share,
                spendLines.stream().mapToLong(s -> Math.max(s.amountMinor(), 0)).toArray());
        List<Source> sources = new ArrayList<>();
        for (int i = 0; i < spendLines.size(); i++) {
            sources.add(new Source(spendLines.get(i).type(), spendLines.get(i).ref(), perLine[i]));
        }
        return new AdShare(share, sources);
    }
}
