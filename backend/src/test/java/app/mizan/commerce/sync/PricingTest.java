package app.mizan.commerce.sync;

import static app.mizan.commerce.sync.ShipmentFixtures.CAIRO;
import static app.mizan.commerce.sync.ShipmentFixtures.at;
import static app.mizan.commerce.sync.ShipmentFixtures.context;
import static app.mizan.commerce.sync.ShipmentFixtures.delivered;
import static app.mizan.commerce.sync.ShipmentFixtures.forward;
import static app.mizan.commerce.sync.ShipmentFixtures.order;
import static app.mizan.commerce.sync.ShipmentFixtures.returned;
import static app.mizan.commerce.sync.ShipmentFixtures.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import app.mizan.commerce.OrderDelivered;
import app.mizan.commerce.PartialDelivery;
import app.mizan.commerce.PaymentMethod;
import app.mizan.commerce.RefusalFeeCollected;
import app.mizan.commerce.sync.History.CodEntry;
import app.mizan.commerce.sync.ShipmentRow.LineRow;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** Final amounts (docs/spec/commerce.md 7.2-7.9) on the 7.4 example: 249.00 + 2 x 239.00 + shipping 50.00. */
class PricingTest {

    /** COD edited from 777.00 to 727.00 before out-for-delivery: a 50.00 concession over the lines. */
    private static ShipmentRow deliveredWithConcession(int deliveredB) {
        ShipmentRow row = forward(77_700);
        ShipmentMachine.apply(row, status(1, "IN_TRANSIT", at(3, 10), 77_700L), CAIRO);
        row.codHistory = new ArrayList<>(History.rebuild(row.initialCodMinor, java.util.List.of(new CodEntry(2,
                "COURIER_DASHBOARD", 77_700, 72_700, at(4, 10), "customer", "p#2")), row.statusHistory));
        ShipmentMachine.apply(row, status(3, "OUT_FOR_DELIVERY", at(5, 9), 72_700L), CAIRO);
        ShipmentMachine.apply(row, delivered(4, at(5, 15), 72_700, deliveredB), CAIRO);
        row.codHistory = new ArrayList<>(History.rebuild(row.initialCodMinor, row.codHistory, row.statusHistory));
        return row;
    }

    @Test
    void theConcessionIsSplitOverTheLinesByLargestRemainder() {
        ShipmentRow row = deliveredWithConcession(2);
        assertThat(row.expectedCod()).isEqualTo(72_700L);

        Pricing.Result result = Pricing.price(row, context(order(PaymentMethod.COD)));

        assertThat(result).isInstanceOf(Pricing.Frozen.class);
        Pricing.Frozen frozen = (Pricing.Frozen) result;
        assertThat(frozen.codDueMinor()).isEqualTo(72_700L);
        assertThat(row.out()).extracting(l -> l.concessionMinor, l -> l.deliveredGrossMinor, l -> l.costMinor)
                .containsExactly(tuple(1_713L, 23_187L, 7_000L), tuple(3_287L, 44_513L, 14_000L));
        OrderDelivered event = (OrderDelivered) frozen.event();
        assertThat(event.codFinalMinor()).isEqualTo(72_700L);
        assertThat(event.shippingGrossMinor()).isEqualTo(5_000L);
        assertThat(event.deliveredOn()).isEqualTo(java.time.LocalDate.of(2026, 11, 5));
        assertThat(event.lines()).hasSize(2);
        assertThat(event.lines().stream().mapToLong(l -> l.netMinor() + l.vatMinor()).sum() + 5_000)
                .isEqualTo(72_700L);
    }

    @Test
    void aPartialDeliveryCarriesTheDeliveredShareAndTheShipping() {
        ShipmentRow row = deliveredWithConcession(1);
        assertThat(row.status).isEqualTo(app.mizan.commerce.ShipmentStatus.PARTIALLY_DELIVERED);

        Pricing.Frozen frozen = (Pricing.Frozen) Pricing.price(row, context(order(PaymentMethod.COD)));

        // 23,187 + HALF_UP(44,513 / 2) + 5,000
        assertThat(frozen.codDueMinor()).isEqualTo(23_187L + 22_257L + 5_000L);
        assertThat(frozen.event()).isInstanceOf(PartialDelivery.class);
        assertThat(row.out()).extracting(l -> l.deliveredQty).containsExactly(1, 1);
    }

    @Test
    void aRefusedParcelOwesOnlyItsRefusalFee() {
        ShipmentRow row = forward(77_700);
        ShipmentMachine.apply(row, status(1, "IN_TRANSIT", at(3, 10), 77_700L), CAIRO);
        ShipmentMachine.apply(row, returned(2, at(5, 15), 5_000), CAIRO);

        Pricing.Frozen frozen = (Pricing.Frozen) Pricing.price(row, context(order(PaymentMethod.COD)));

        assertThat(frozen.codDueMinor()).isEqualTo(5_000L);
        RefusalFeeCollected fee = (RefusalFeeCollected) frozen.event();
        assertThat(fee.feeVatMinor()).isEqualTo(Pricing.vatInGross(5_000, 1400)).isEqualTo(614L);
        assertThat(fee.taxCode()).isEqualTo("EG-VAT-14");
        assertThat(row.out()).extracting(l -> l.deliveredQty).containsExactly(0, 0);

        ShipmentRow noFee = forward(77_700);
        ShipmentMachine.apply(noFee, returned(2, at(5, 15), 0), CAIRO);
        Pricing.Frozen nothing = (Pricing.Frozen) Pricing.price(noFee, context(order(PaymentMethod.COD)));
        assertThat(nothing.codDueMinor()).isZero();
        assertThat(nothing.event()).isNull();
    }

    @Test
    void referenceOnlyShipmentsArePricedWithoutAnEvent() {
        ShipmentRow row = deliveredWithConcession(2);
        row.referenceOnly = true;

        Pricing.Frozen frozen = (Pricing.Frozen) Pricing.price(row, context(order(PaymentMethod.COD)));

        assertThat(frozen.codDueMinor()).isEqualTo(72_700L);
        assertThat(frozen.event()).isNull();
    }

    @Test
    void guardsBlockThePosting() {
        ShipmentRow prepaid = deliveredWithConcession(2);
        assertThat(Pricing.price(prepaid, context(order(PaymentMethod.PREPAID))))
                .isEqualTo(new Pricing.Blocked("prepaid_not_supported",
                        "the prepaid order has no captured payment"));
        ShipmentRow paid = deliveredWithConcession(2);
        Pricing.OrderFacts base = order(PaymentMethod.PREPAID);
        Pricing.OrderFacts captured = new Pricing.OrderFacts(base.id(), base.orderNumber(), base.paymentMethod(),
                base.currency(), base.shippingGrossMinor(), base.shippingVatMinor(), base.shippingTaxCode(),
                base.lines(), 77_700, "SHOPIFY");
        Pricing.Frozen prepaidFrozen = (Pricing.Frozen) Pricing.price(paid, context(captured));
        OrderDelivered prepaidEvent = (OrderDelivered) prepaidFrozen.event();
        // r2c 4.5: no concession on a prepaid order; the capture covers the whole delivered gross and shipping
        assertThat(prepaidEvent.prepaidMinor()).isEqualTo(77_700L);
        assertThat(prepaidEvent.codFinalMinor()).isZero();
        assertThat(prepaidEvent.paymentMethod()).isEqualTo("PREPAID");
        assertThat(prepaidFrozen.codDueMinor()).isZero();

        ShipmentRow noCost = deliveredWithConcession(2);
        Pricing.Context withoutCosts = new Pricing.Context(order(PaymentMethod.COD), true, 0, java.util.List.of(),
                (p, d) -> null, p -> null, 1400, "EG-VAT-14");
        Pricing.Frozen frozen = (Pricing.Frozen) Pricing.price(noCost, withoutCosts);
        assertThat(frozen.costMissing()).containsExactly("SB-CLN-001", "SB-TNR-001");
        assertThat(noCost.out()).extracting(l -> l.costMinor).containsExactly(0L, 0L);
    }

    @Test
    void vatAndProRataRoundHalfUp() {
        assertThat(Pricing.vatInGross(24_900, 1400)).isEqualTo(3_058L);
        assertThat(Pricing.vatInGross(0, 1400)).isZero();
        assertThat(Pricing.proRata(44_513, 1, 2)).isEqualTo(22_257L);
        assertThat(Pricing.proRata(-27_900, 1, 2)).isEqualTo(-13_950L);
        assertThat(LineRow.class).isNotNull();
    }
}
