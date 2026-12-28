package app.mizan.seed;

import app.mizan.commerce.BackfillRecord;
import app.mizan.commerce.StoreOrderSource;
import app.mizan.platform.tenancy.TenantContext;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The Sahra store's pre-cut-over orders for the commerce backfill ({@link StoreOrderSource}), read from the generator's
 * {@code backfill-orders.jsonl}. It answers for the SEED tenant's EG01 only (every other tenant and entity gets an empty
 * page), so the commerce backfill job of a sandbox or a real tenant never imports the fictional store. The cursor is the
 * index of the next record; pages are deterministic.
 */
@Component
class SeedStoreOrderSource implements StoreOrderSource {

    private final SeedWorld world;

    SeedStoreOrderSource(SeedWorld world) {
        this.world = world;
    }

    @Override
    public String name() {
        return "seed";
    }

    @Override
    public Page openOrders(UUID entityId, LocalDate cutOverDate, String cursor, int limit) {
        if (!SeedIds.TENANT.equals(TenantContext.current().orElse(null)) || !SeedIds.EG01.equals(entityId)) {
            return Page.last(List.of());
        }
        List<BackfillRecord> all = world.backfill();
        int from = cursor == null ? 0 : Integer.parseInt(cursor);
        int to = Math.min(all.size(), from + Math.max(1, limit));
        List<BackfillRecord> page = all.subList(Math.min(from, all.size()), to).stream()
                .filter(r -> orderedBefore(r, cutOverDate))
                .toList();
        return new Page(page, to >= all.size() ? null : Integer.toString(to));
    }

    /** Shopify {@code created_at} (ISO offset date-time) before the cut-over date; unparsable records pass through. */
    private static boolean orderedBefore(BackfillRecord record, LocalDate cutOverDate) {
        String createdAt = record.order().path("created_at").asString("");
        if (createdAt.length() < 10 || cutOverDate == null) {
            return true;
        }
        return LocalDate.parse(createdAt.substring(0, 10)).isBefore(cutOverDate);
    }
}
