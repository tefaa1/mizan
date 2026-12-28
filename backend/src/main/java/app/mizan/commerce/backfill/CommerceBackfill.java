package app.mizan.commerce.backfill;

import app.mizan.commerce.BackfillRecord;
import app.mizan.commerce.BackfillResult;
import app.mizan.commerce.CommerceSeedHooks;
import app.mizan.commerce.ReferenceOrderBackfill;
import app.mizan.commerce.StoreOrderSource;
import app.mizan.commerce.support.CommerceRejected;
import app.mizan.commerce.sync.CommerceStore;
import app.mizan.commerce.sync.CommerceSync;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.time.AppClock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The cut-over backfill ({@link ReferenceOrderBackfill}, docs/spec/commerce.md 9) and the seed hooks
 * ({@link CommerceSeedHooks}): imports reference-only orders from records or from every {@link StoreOrderSource}, and
 * sweeps final shipments whose amounts wait for a courier sequence gap (8.4).
 */
@Service
class CommerceBackfill implements ReferenceOrderBackfill, CommerceSeedHooks {

    static final int PAGE_SIZE = 200;

    private final CommerceSync sync;
    private final CommerceStore store;
    private final AuditLog audit;
    private final ObjectProvider<StoreOrderSource> sources;
    private final LegalEntities entities;
    private final BusinessCalendar calendar;
    private final AppClock clock;
    private final int graceBusinessDays;

    CommerceBackfill(CommerceSync sync, CommerceStore store, AuditLog audit, ObjectProvider<StoreOrderSource> sources,
            LegalEntities entities, BusinessCalendar calendar, AppClock clock,
            @Value("${app.commerce.gap-grace-business-days:2}") int graceBusinessDays) {
        this.sync = sync;
        this.store = store;
        this.audit = audit;
        this.sources = sources;
        this.entities = entities;
        this.calendar = calendar;
        this.clock = clock;
        this.graceBusinessDays = graceBusinessDays;
    }

    @Override
    @Transactional
    public BackfillResult importReferenceOrders(UUID entityId, List<BackfillRecord> records) {
        int orders = 0;
        int shipments = 0;
        int present = 0;
        List<String> rejected = new ArrayList<>();
        for (BackfillRecord record : records) {
            String label = record.order().path("name").asString(record.order().path("id").asString("?"));
            try {
                switch (sync.importReference(entityId, record.order(), record.shipment())) {
                    case ALREADY_PRESENT -> present++;
                    case ORDER_ONLY -> orders++;
                    case WITH_SHIPMENT -> {
                        orders++;
                        shipments++;
                    }
                }
            } catch (CommerceRejected e) {
                rejected.add(label + ": " + e.getMessage());
            }
        }
        BackfillResult result = new BackfillResult(orders, shipments, present, rejected);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("ordersImported", orders);
        data.put("shipmentsImported", shipments);
        data.put("alreadyPresent", present);
        data.put("rejected", rejected.size());
        audit.recordForEntity(entityId, "commerce.backfill_imported", "entity", entityId.toString(),
                "Cut-over backfill: " + orders + " reference-only orders imported", data);
        return result;
    }

    @Override
    @Transactional
    public BackfillResult backfillFromSources(UUID entityId) {
        LegalEntity entity = entities.find(entityId)
                .orElseThrow(() -> new IllegalArgumentException("unknown entity " + entityId));
        int orders = 0;
        int shipments = 0;
        int present = 0;
        List<String> rejected = new ArrayList<>();
        for (StoreOrderSource source : sources.orderedStream().toList()) {
            if (entity.cutOverDate() == null) {
                rejected.add(source.name() + ": the entity has no cut-over date");
                continue;
            }
            String cursor = null;
            do {
                StoreOrderSource.Page page = source.openOrders(entityId, entity.cutOverDate(), cursor, PAGE_SIZE);
                BackfillResult part = importReferenceOrders(entityId, page.records());
                orders += part.ordersImported();
                shipments += part.shipmentsImported();
                present += part.alreadyPresent();
                rejected.addAll(part.rejected());
                cursor = page.nextCursor();
            } while (cursor != null);
        }
        return new BackfillResult(orders, shipments, present, rejected);
    }

    @Override
    @Transactional
    public int sweepShipments(UUID entityId) {
        LocalDate today = clock.today();
        int frozen = 0;
        for (CommerceStore.ShipmentLocation s : store.unfrozenFinal(entityId)) {
            CommerceSync.Settled settled = sync.resettle(s.shipmentId(), s.orderId(), false);
            if (settled == CommerceSync.Settled.WAITING) {
                Optional<LocalDate> last = sync.lastEventOn(s.shipmentId());
                boolean graceOver = last.isEmpty()
                        || !calendar.addBusinessDays(entityId, last.get(), graceBusinessDays).isAfter(today);
                if (graceOver) {
                    settled = sync.resettle(s.shipmentId(), s.orderId(), true);
                }
            }
            if (settled == CommerceSync.Settled.FROZEN) {
                frozen++;
            }
        }
        return frozen;
    }
}
