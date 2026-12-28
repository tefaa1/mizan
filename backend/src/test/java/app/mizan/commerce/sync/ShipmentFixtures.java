package app.mizan.commerce.sync;

import app.mizan.commerce.PaymentMethod;
import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import app.mizan.commerce.sync.History.QtyLine;
import app.mizan.commerce.sync.History.StatusEntry;
import app.mizan.commerce.sync.ShipmentRow.LineRow;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Shipment rows and events for the unit tests of the sync package (the docs/spec/commerce.md 7.4 example order). */
final class ShipmentFixtures {

    static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");
    static final UUID LINE_A = UUID.fromString("00000000-0000-0000-00aa-000000000001");
    static final UUID LINE_B = UUID.fromString("00000000-0000-0000-00aa-000000000002");

    private ShipmentFixtures() {
    }

    /** 249.00 x1 (SB-CLN-001) and 239.00 x2 (SB-TNR-001), shipping 50.00, COD order (7.4). */
    static Pricing.OrderFacts order(PaymentMethod method) {
        Map<UUID, Pricing.OrderLineFacts> lines = new LinkedHashMap<>();
        lines.put(LINE_A, new Pricing.OrderLineFacts(LINE_A, "SB-CLN-001", 1, 24_900, Pricing.vatInGross(24_900, 1400),
                "EG-VAT-14", 1400));
        lines.put(LINE_B, new Pricing.OrderLineFacts(LINE_B, "SB-TNR-001", 2, 47_800, Pricing.vatInGross(47_800, 1400),
                "EG-VAT-14", 1400));
        return new Pricing.OrderFacts(UUID.randomUUID(), "SB8240", method, "EGP", 5_000,
                Pricing.vatInGross(5_000, 1400), "EG-VAT-14", lines);
    }

    static ShipmentRow forward(long initialCod) {
        ShipmentRow row = new ShipmentRow();
        row.id = UUID.randomUUID();
        row.entityId = UUID.randomUUID();
        row.orderId = UUID.randomUUID();
        row.awb = "NE7204109229";
        row.awbNormalized = "NE7204109229";
        row.kind = ShipmentKind.FORWARD;
        row.status = ShipmentStatus.CREATED;
        row.currency = "EGP";
        row.providerPartyId = UUID.randomUUID();
        row.initialCodMinor = initialCod;
        row.lines.add(LineRow.of(UUID.randomUUID(), 1, "OUT", LINE_A, UUID.randomUUID(), "SB-CLN-001", 1, 24_900,
                "EG-VAT-14", 1400));
        row.lines.add(LineRow.of(UUID.randomUUID(), 2, "OUT", LINE_B, UUID.randomUUID(), "SB-TNR-001", 2, 47_800,
                "EG-VAT-14", 1400));
        return row;
    }

    static Instant at(int day, int hour) {
        return LocalDate.of(2026, 11, day).atTime(hour, 0).atZone(CAIRO).toInstant();
    }

    static StatusEntry status(int seq, String status, Instant at, Long cod) {
        return new StatusEntry(seq, status, at, cod, "p#" + seq, false, null, null, null, null, List.of(), List.of());
    }

    static StatusEntry delivered(int seq, Instant at, long collected, int deliveredB) {
        String label = deliveredB == 2 ? "DELIVERED" : "PARTIALLY_DELIVERED";
        return new StatusEntry(seq, label, at, null, "p#" + seq, false, null, collected, 0L, null,
                List.of(new QtyLine("SB-CLN-001", 1, 1), new QtyLine("SB-TNR-001", 2, deliveredB)), List.of());
    }

    static StatusEntry returned(int seq, Instant at, long fee) {
        return new StatusEntry(seq, "RETURNED", at, null, "p#" + seq, false, null, fee, fee, "REFUSED",
                List.of(new QtyLine("SB-CLN-001", 1, 0), new QtyLine("SB-TNR-001", 2, 0)), List.of());
    }

    static Pricing.Context context(Pricing.OrderFacts order) {
        return new Pricing.Context(order, true, 0, List.of(), (product, on) -> 7_000L, product -> null, 1400,
                "EG-VAT-14");
    }
}
