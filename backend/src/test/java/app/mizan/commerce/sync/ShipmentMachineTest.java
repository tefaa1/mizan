package app.mizan.commerce.sync;

import static app.mizan.commerce.sync.ShipmentFixtures.CAIRO;
import static app.mizan.commerce.sync.ShipmentFixtures.at;
import static app.mizan.commerce.sync.ShipmentFixtures.delivered;
import static app.mizan.commerce.sync.ShipmentFixtures.forward;
import static app.mizan.commerce.sync.ShipmentFixtures.returned;
import static app.mizan.commerce.sync.ShipmentFixtures.status;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import app.mizan.commerce.sync.History.QtyLine;
import app.mizan.commerce.sync.History.StatusEntry;
import app.mizan.commerce.sync.ShipmentMachine.Result;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The physical status machine (docs/spec/commerce.md 6.1): incremental, order-independent, late events never regress. */
class ShipmentMachineTest {

    static final List<StatusEntry> TIMELINE = List.of(status(1, "IN_TRANSIT", at(3, 10), 77_700L),
            status(3, "OUT_FOR_DELIVERY", at(5, 9), 72_700L), delivered(4, at(5, 15), 72_700, 2));

    @Test
    void everyArrivalOrderEndsInTheSameState() {
        for (List<StatusEntry> order : permutations(TIMELINE)) {
            ShipmentRow row = forward(77_700);
            order.forEach(e -> ShipmentMachine.apply(row, e, CAIRO));

            assertThat(row.status).as(order.toString()).isEqualTo(ShipmentStatus.DELIVERED);
            assertThat(row.lastSequence).isEqualTo(4);
            assertThat(row.finalSequence).isEqualTo(4);
            assertThat(row.ofdSequence).isEqualTo(3);
            assertThat(row.pickedUpOn).isEqualTo(LocalDate.of(2026, 11, 3));
            assertThat(row.outForDeliveryOn).isEqualTo(LocalDate.of(2026, 11, 5));
            assertThat(row.deliveredOn).isEqualTo(LocalDate.of(2026, 11, 5));
            assertThat(row.finalCodMinor).isEqualTo(72_700L);
            assertThat(row.statusHistory).hasSize(3).allMatch(e -> e.rejected() == null);
        }
    }

    @Test
    void aReplayIsADuplicateAndALateEventOnlyFillsDates() {
        ShipmentRow row = forward(77_700);
        ShipmentMachine.apply(row, delivered(4, at(5, 15), 72_700, 2), CAIRO);

        assertThat(ShipmentMachine.apply(row, delivered(4, at(5, 15), 72_700, 2), CAIRO).result())
                .isEqualTo(Result.DUPLICATE);
        var late = ShipmentMachine.apply(row, status(3, "OUT_FOR_DELIVERY", at(5, 9), null), CAIRO);
        assertThat(late.result()).isEqualTo(Result.LATE);
        assertThat(row.status).isEqualTo(ShipmentStatus.DELIVERED);
        assertThat(row.outForDeliveryOn).isEqualTo(LocalDate.of(2026, 11, 5));
        assertThat(row.statusHistory).filteredOn(e -> e.seq() == 3).singleElement()
                .satisfies(e -> assertThat(e.applied()).isFalse());
    }

    @Test
    void aContradictionAfterTheFinalStatusIsRecordedNotApplied() {
        ShipmentRow row = forward(77_700);
        TIMELINE.forEach(e -> ShipmentMachine.apply(row, e, CAIRO));

        var outcome = ShipmentMachine.apply(row, returned(5, at(6, 10), 0), CAIRO);

        assertThat(outcome.result()).isEqualTo(Result.REJECTED);
        assertThat(outcome.reason()).isEqualTo("transition_DELIVERED_to_RETURNED");
        assertThat(row.status).isEqualTo(ShipmentStatus.DELIVERED);
        assertThat(row.lastSequence).isEqualTo(4);
        assertThat(row.returnedOn).isNull();
    }

    @Test
    void aLostParcelCanStillBeDeliveredButNotGoBackInTransit() {
        ShipmentRow row = forward(77_700);
        ShipmentMachine.apply(row, status(1, "IN_TRANSIT", at(3, 10), 77_700L), CAIRO);
        ShipmentMachine.apply(row, status(2, "LOST", at(8, 10), null), CAIRO);
        assertThat(row.lostOn).isEqualTo(LocalDate.of(2026, 11, 8));

        assertThat(ShipmentMachine.apply(row, status(3, "IN_TRANSIT", at(9, 10), null), CAIRO).result())
                .isEqualTo(Result.REJECTED);
        assertThat(ShipmentMachine.apply(row, delivered(4, at(10, 10), 77_700, 2), CAIRO).result())
                .isEqualTo(Result.APPLIED);
        assertThat(row.status).isEqualTo(ShipmentStatus.DELIVERED);
    }

    @Test
    void aForwardFinalEventIsNormalisedByItsQuantities() {
        ShipmentRow partial = forward(77_700);
        var outcome = ShipmentMachine.apply(partial, new StatusEntry(4, "DELIVERED", at(5, 15), null, "p", false,
                null, 50_000L, null, null, List.of(new QtyLine("SB-CLN-001", 1, 1), new QtyLine("SB-TNR-001", 2, 1)),
                List.of()), CAIRO);
        assertThat(partial.status).isEqualTo(ShipmentStatus.PARTIALLY_DELIVERED);
        assertThat(outcome.normalisedFrom()).isEqualTo("DELIVERED");

        ShipmentRow none = forward(77_700);
        ShipmentMachine.apply(none, new StatusEntry(4, "PARTIALLY_DELIVERED", at(5, 15), null, "p", false, null, 0L,
                null, null, List.of(new QtyLine("SB-CLN-001", 1, 0), new QtyLine("SB-TNR-001", 2, 0)), List.of()),
                CAIRO);
        assertThat(none.status).isEqualTo(ShipmentStatus.RETURNED);
        assertThat(none.refusalFeeMinor).isZero();
        assertThat(none.returnedOn).isEqualTo(LocalDate.of(2026, 11, 5));
    }

    @Test
    void onlyAForwardShipmentCanBePartiallyDelivered() {
        ShipmentRow exchange = forward(16_000);
        exchange.kind = ShipmentKind.EXCHANGE;
        var outcome = ShipmentMachine.apply(exchange, new StatusEntry(4, "PARTIALLY_DELIVERED", at(5, 15), null, "p",
                false, null, 0L, null, null, List.of(), List.of()), CAIRO);
        assertThat(outcome.result()).isEqualTo(Result.REJECTED);
        assertThat(exchange.status).isEqualTo(ShipmentStatus.CREATED);
        assertThat(ShipmentMachine.apply(exchange, status(5, "TELEPORTED", at(5, 16), null), CAIRO).reason())
                .isEqualTo("unknown_status");
    }

    @Test
    void theTransitionTable() {
        assertThat(ShipmentMachine.allowed(ShipmentStatus.CREATED, ShipmentStatus.DELIVERED)).isTrue();
        assertThat(ShipmentMachine.allowed(ShipmentStatus.OUT_FOR_DELIVERY, ShipmentStatus.IN_TRANSIT)).isTrue();
        assertThat(ShipmentMachine.allowed(ShipmentStatus.LOST, ShipmentStatus.RETURNED)).isTrue();
        assertThat(ShipmentMachine.allowed(ShipmentStatus.LOST, ShipmentStatus.OUT_FOR_DELIVERY)).isFalse();
        assertThat(ShipmentMachine.allowed(ShipmentStatus.RETURNED, ShipmentStatus.DELIVERED)).isFalse();
        assertThat(ShipmentMachine.allowed(ShipmentStatus.CANCELLED, ShipmentStatus.IN_TRANSIT)).isFalse();
        assertThat(ShipmentMachine.courierStatus("CANCELLED")).isEmpty();
    }

    static <T> List<List<T>> permutations(List<T> items) {
        if (items.isEmpty()) {
            return List.of(List.of());
        }
        List<List<T>> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            List<T> rest = new ArrayList<>(items);
            T head = rest.remove(i);
            for (List<T> tail : permutations(rest)) {
                List<T> p = new ArrayList<>();
                p.add(head);
                p.addAll(tail);
                out.add(p);
            }
        }
        return out;
    }
}
