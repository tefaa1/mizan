package app.mizan.commerce.sync;

import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import app.mizan.commerce.sync.History.QtyLine;
import app.mizan.commerce.sync.History.StatusEntry;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The physical status machine of a shipment (docs/spec/commerce.md 6.1, decision D6). Pure: works on a
 * {@link ShipmentRow} in memory. Every courier event is appended to the timeline; it is applied only when its sequence
 * is above the last applied one and the transition is allowed, so a late event never regresses the state. Dates are a
 * fold over the timeline, whatever the arrival order.
 */
public final class ShipmentMachine {

    /** What happened to an arriving status event. */
    public enum Result {
        /** Its sequence was already in the timeline: a replay, nothing changed. */
        DUPLICATE,
        /** Applied: the status moved (or a repeat scan refreshed the last event). */
        APPLIED,
        /** Late (sequence at or below the last applied one): recorded, fills missing dates only. */
        LATE,
        /** Contradicts the current status or a guard: recorded with {@code applied = false}. */
        REJECTED
    }

    /** The outcome of {@link #apply}. */
    public record Outcome(Result result, ShipmentStatus from, ShipmentStatus to, String reason, String normalisedFrom) {

        boolean becameFinal() {
            return result == Result.APPLIED && to.isFinal();
        }
    }

    private static final Set<ShipmentStatus> COURIER = EnumSet.of(ShipmentStatus.IN_TRANSIT,
            ShipmentStatus.OUT_FOR_DELIVERY, ShipmentStatus.DELIVERED, ShipmentStatus.PARTIALLY_DELIVERED,
            ShipmentStatus.RETURNED, ShipmentStatus.LOST);

    private ShipmentMachine() {
    }

    /** The courier status of a label; empty for a label that is not a courier status. */
    public static Optional<ShipmentStatus> courierStatus(String label) {
        try {
            ShipmentStatus status = ShipmentStatus.valueOf(label);
            return COURIER.contains(status) ? Optional.of(status) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** True when the table of 6.1 allows {@code from -> to} (for an event with a higher sequence). */
    public static boolean allowed(ShipmentStatus from, ShipmentStatus to) {
        return switch (from) {
            case CREATED -> COURIER.contains(to);
            case IN_TRANSIT, OUT_FOR_DELIVERY -> COURIER.contains(to);
            case LOST -> to.isFinal();
            case DELIVERED, PARTIALLY_DELIVERED, RETURNED, CANCELLED -> false;
        };
    }

    /**
     * The status a FORWARD final event means by its quantities (6.1 guards): all delivered = DELIVERED, none = RETURNED,
     * mixed = PARTIALLY_DELIVERED. A missing {@code deliveredQuantity} means the whole quantity.
     */
    public static ShipmentStatus byQuantities(ShipmentStatus label, List<QtyLine> lines) {
        if (lines.isEmpty()) {
            return label;
        }
        boolean all = true;
        boolean none = true;
        for (QtyLine line : lines) {
            int delivered = line.deliveredQuantity() == null ? line.quantity() : line.deliveredQuantity();
            all &= delivered == line.quantity();
            none &= delivered == 0;
        }
        return all ? ShipmentStatus.DELIVERED : none ? ShipmentStatus.RETURNED : ShipmentStatus.PARTIALLY_DELIVERED;
    }

    /** Appends {@code event} to the row's timeline and applies it when allowed (6.1). */
    public static Outcome apply(ShipmentRow row, StatusEntry event, ZoneId zone) {
        ShipmentStatus from = row.status;
        if (row.statusHistory.stream().anyMatch(e -> e.seq() == event.seq())) {
            return new Outcome(Result.DUPLICATE, from, from, null, null);
        }
        ShipmentStatus label = courierStatus(event.status()).orElse(null);
        if (label == null) {
            return reject(row, event, from, "unknown_status", zone);
        }
        if (event.seq() <= row.lastSequence) {
            row.statusHistory.add(event.withApplied(false, null));
            refillDates(row, zone);
            return new Outcome(Result.LATE, from, from, "late", null);
        }
        ShipmentStatus target = label;
        String normalisedFrom = null;
        if (label == ShipmentStatus.PARTIALLY_DELIVERED && row.kind != ShipmentKind.FORWARD) {
            return reject(row, event, from, "partial_delivery_of_" + row.kind.name().toLowerCase(), zone);
        }
        if (row.kind == ShipmentKind.FORWARD
                && (label == ShipmentStatus.DELIVERED || label == ShipmentStatus.PARTIALLY_DELIVERED)) {
            target = byQuantities(label, event.lines());
            if (target != label) {
                normalisedFrom = label.name();
            }
        }
        if (!allowed(from, target)) {
            return reject(row, event, from, "transition_" + from + "_to_" + target, zone);
        }
        row.statusHistory.add(event.withApplied(true, null));
        row.status = target;
        row.lastSequence = event.seq();
        row.lastEventAt = event.occurredAt();
        row.lastEventOn = event.occurredAt().atZone(zone).toLocalDate();
        if (target.isFinal()) {
            row.finalSequence = event.seq();
            row.finalCodMinor = event.collectedCodMinor();
            row.refusalFeeMinor = target == ShipmentStatus.RETURNED
                    ? Long.valueOf(event.refusalFeeMinor() == null ? 0L : event.refusalFeeMinor())
                    : event.refusalFeeMinor();
            row.returnReason = event.returnReason();
        }
        refillDates(row, zone);
        return new Outcome(Result.APPLIED, from, target, null, normalisedFrom);
    }

    private static Outcome reject(ShipmentRow row, StatusEntry event, ShipmentStatus from, String reason, ZoneId zone) {
        row.statusHistory.add(event.withApplied(false, reason));
        refillDates(row, zone);
        return new Outcome(Result.REJECTED, from, from, reason, null);
    }

    /**
     * Recomputes the event dates from the timeline (6.1 "dates are filled from their own events"): the first
     * IN_TRANSIT (else the first courier event) is the pickup, the latest OUT_FOR_DELIVERY at or below the final (else
     * the last applied) sequence is the out-for-delivery, the final event's date is the delivery or return date, the
     * latest applied LOST is the loss date. Contradicting events never count.
     */
    static void refillDates(ShipmentRow row, ZoneId zone) {
        List<StatusEntry> usable = new ArrayList<>(row.statusHistory.stream().filter(e -> e.rejected() == null)
                .toList());
        usable.sort(Comparator.comparingInt(StatusEntry::seq));
        if (usable.isEmpty()) {
            return;
        }
        StatusEntry pickup = usable.stream().filter(e -> e.status().equals("IN_TRANSIT")).findFirst()
                .orElse(usable.getFirst());
        row.pickedUpOn = pickup.occurredAt().atZone(zone).toLocalDate();
        int bound = row.finalSequence != null ? row.finalSequence : row.lastSequence;
        StatusEntry ofd = null;
        for (StatusEntry e : usable) {
            if (e.status().equals("OUT_FOR_DELIVERY") && e.seq() <= bound) {
                ofd = e;
            }
        }
        row.ofdSequence = ofd == null ? null : ofd.seq();
        row.outForDeliveryOn = ofd == null ? null : ofd.occurredAt().atZone(zone).toLocalDate();
        row.deliveredOn = null;
        row.returnedOn = null;
        row.finalEntry().ifPresent(f -> {
            if (row.status == ShipmentStatus.RETURNED) {
                row.returnedOn = f.occurredAt().atZone(zone).toLocalDate();
            } else if (row.status.isFinal()) {
                row.deliveredOn = f.occurredAt().atZone(zone).toLocalDate();
            }
        });
        usable.stream().filter(e -> e.applied() && e.status().equals("LOST")).reduce((a, b) -> b)
                .ifPresent(lost -> row.lostOn = lost.occurredAt().atZone(zone).toLocalDate());
    }
}
