package app.mizan.commerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The SPEC 4.3 event contract of commerce: keys, the event of each final state, balanced payloads, member names. */
class CommerceEventsTest {

    static final UUID SHIPMENT = UUID.fromString("0193a5c0-0000-7000-8000-000000000001");
    static final UUID ORDER = UUID.fromString("0193a5c0-0000-7000-8000-000000000002");
    static final UUID NILE = UUID.fromString("00000000-0000-0000-0005-000000000002");
    static final LocalDate ON = LocalDate.of(2026, 11, 22);

    /** The legitimate COD edit of the R1 world: 777.00 cut to 727.00 before out-for-delivery, spread over two lines. */
    static OrderDelivered delivered() {
        return new OrderDelivered(SHIPMENT, "NE7204109229", ORDER, "SB8240", NILE, ON, 72_700,
                List.of(new DeliveredLine(UUID.randomUUID(), "SB-CLN-001", 1, 1, 23_187, 20_339, 2_848, "EG-VAT-14",
                                7_100),
                        new DeliveredLine(UUID.randomUUID(), "SB-TNR-001", 2, 2, 44_513, 39_046, 5_467, "EG-VAT-14",
                                13_310)),
                5_000, 4_386, 614, "EGP", 0, "EG-VAT-14");
    }

    @Test
    void keysFollowSpec43() {
        assertThat(CommerceEvents.key(CommerceEvents.ORDER_DELIVERED, SHIPMENT)).isEqualTo("OrderDelivered:" + SHIPMENT);
        assertThat(CommerceEvents.key(CommerceEvents.PARTIAL_DELIVERY, SHIPMENT)).isEqualTo("PartialDelivery:" + SHIPMENT);
        assertThat(CommerceEvents.key(CommerceEvents.REFUSAL_FEE_COLLECTED, SHIPMENT))
                .isEqualTo("RefusalFeeCollected:" + SHIPMENT);
        assertThat(CommerceEvents.key(CommerceEvents.EXCHANGE_DELIVERED, SHIPMENT))
                .isEqualTo("ExchangeDelivered:" + SHIPMENT);
        assertThat(CommerceEvents.key(CommerceEvents.RETURN_PICKUP_REFUND_PAID_BY_COURIER, SHIPMENT))
                .isEqualTo("ReturnPickupRefund:" + SHIPMENT);
        assertThat(CommerceEvents.key(CommerceEvents.CASH_COLLECTED, SHIPMENT)).isEqualTo("CashCollected:" + SHIPMENT);
        assertThatThrownBy(() -> CommerceEvents.key("RemittanceVerified", SHIPMENT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(delivered().eventKey()).isEqualTo("OrderDelivered:" + SHIPMENT);
        assertThat(delivered().openItemKey()).isEqualTo("SHIPMENT:NE7204109229");
    }

    @Test
    void eachFinalStateProducesAtMostOneEvent() {
        assertThat(CommerceEvents.eventTypeFor(ShipmentKind.FORWARD, ShipmentStatus.DELIVERED, 0, false))
                .contains(CommerceEvents.ORDER_DELIVERED);
        assertThat(CommerceEvents.eventTypeFor(ShipmentKind.FORWARD, ShipmentStatus.PARTIALLY_DELIVERED, 0, false))
                .contains(CommerceEvents.PARTIAL_DELIVERY);
        assertThat(CommerceEvents.eventTypeFor(ShipmentKind.FORWARD, ShipmentStatus.RETURNED, 5_000, false))
                .contains(CommerceEvents.REFUSAL_FEE_COLLECTED);
        assertThat(CommerceEvents.eventTypeFor(ShipmentKind.FORWARD, ShipmentStatus.RETURNED, 0, false))
                .as("a refused parcel books no revenue").isEmpty();
        assertThat(CommerceEvents.eventTypeFor(ShipmentKind.EXCHANGE, ShipmentStatus.DELIVERED, 0, false))
                .contains(CommerceEvents.EXCHANGE_DELIVERED);
        assertThat(CommerceEvents.eventTypeFor(ShipmentKind.RETURN_PICKUP, ShipmentStatus.DELIVERED, 0, false))
                .contains(CommerceEvents.RETURN_PICKUP_REFUND_PAID_BY_COURIER);
        assertThat(CommerceEvents.eventTypeFor(ShipmentKind.CASH_COLLECTION, ShipmentStatus.DELIVERED, 0, false))
                .contains(CommerceEvents.CASH_COLLECTED);
        assertThat(CommerceEvents.eventTypeFor(ShipmentKind.FORWARD, ShipmentStatus.DELIVERED, 0, true))
                .as("reference-only shipments never post").isEmpty();
        for (ShipmentStatus status : List.of(ShipmentStatus.CREATED, ShipmentStatus.IN_TRANSIT,
                ShipmentStatus.OUT_FOR_DELIVERY, ShipmentStatus.LOST, ShipmentStatus.CANCELLED)) {
            for (ShipmentKind kind : ShipmentKind.values()) {
                assertThat(CommerceEvents.eventTypeFor(kind, status, 5_000, false)).as(kind + " " + status).isEmpty();
            }
        }
        assertThat(ShipmentStatus.RETURNED.isFinal()).isTrue();
        assertThat(ShipmentStatus.LOST.isFinal()).isFalse();
        assertThat(ShipmentStatus.LOST.isTerminal()).isTrue();
        assertThat(ShipmentStatus.OUT_FOR_DELIVERY.isTerminal()).isFalse();
    }

    @Test
    void deliveryPayloadsBalanceByConstruction() {
        OrderDelivered ok = delivered();
        assertThat(ok.codFinalMinor() + ok.depositAppliedMinor())
                .isEqualTo(ok.lines().stream().mapToLong(DeliveredLine::grossMinor).sum() + ok.shippingGrossMinor());

        assertThatThrownBy(() -> new OrderDelivered(SHIPMENT, "NE7204109229", ORDER, "SB8240", NILE, ON, 77_700,
                ok.lines(), 5_000, 4_386, 614, "EGP", 0, "EG-VAT-14"))
                .as("the collected amount differs from the lines").hasMessageContaining("does not balance");
        assertThat(new OrderDelivered(SHIPMENT, "NE7204109229", ORDER, "SB8240", NILE, ON, 36_350, ok.lines(), 5_000,
                4_386, 614, "EGP", 36_350, "EG-VAT-14").depositAppliedMinor())
                .as("a deposit collected earlier covers the rest").isEqualTo(36_350);
        assertThatThrownBy(() -> new OrderDelivered(SHIPMENT, "ne-7204109229", ORDER, "SB8240", NILE, ON, 72_700,
                ok.lines(), 5_000, 4_386, 614, "EGP", 0, "EG-VAT-14"))
                .as("payload AWBs are normalised").hasMessageContaining("normalised");

        List<DeliveredLine> partial = new ArrayList<>(ok.lines());
        partial.set(1, new DeliveredLine(partial.get(1).orderLineId(), "SB-TNR-001", 2, 0, 0, 0, 0, "EG-VAT-14", 0));
        PartialDelivery partialDelivery = new PartialDelivery(SHIPMENT, "NE7204109219", ORDER, "SB8245", NILE, ON,
                28_187, partial, 5_000, 4_386, 614, "EGP", 0, "EG-VAT-14");
        assertThat(partialDelivery.eventKey()).startsWith("PartialDelivery:");
        assertThatThrownBy(() -> new PartialDelivery(SHIPMENT, "NE7204109219", ORDER, "SB8245", NILE, ON, 72_700,
                ok.lines(), 5_000, 4_386, 614, "EGP", 0, "EG-VAT-14"))
                .as("nothing refused").hasMessageContaining("deliveredQty < qty");
        assertThatThrownBy(() -> new DeliveredLine(null, "SB-TNR-001", 2, 0, 100, 88, 12, "EG-VAT-14", 0))
                .as("a refused line carries no amounts").hasMessageContaining("refused");
        assertThatThrownBy(() -> new DeliveredLine(null, "SB-TNR-001", 2, 3, 100, 88, 12, "EG-VAT-14", 0))
                .hasMessageContaining("outside");
        assertThatThrownBy(() -> new DeliveredLine(null, "SB-TNR-001", 2, 2, 100, 88, 11, "EG-VAT-14", 0))
                .hasMessageContaining("gross");
    }

    @Test
    void exchangeAndReturnPickupPayloadsBalance() {
        DeliveredLine original = new DeliveredLine(UUID.randomUUID(), "SB-CLN-001", 1, 1, 24_900, 21_842, 3_058,
                "EG-VAT-14", 7_140);
        DeliveredLine replacement = new DeliveredLine(null, "SB-CLN-003", 1, 1, 32_900, 28_860, 4_040, "EG-VAT-14",
                9_810);
        ExchangeDelivered exchange = new ExchangeDelivered(SHIPMENT, "NE7204107825", NILE, ON, 8_000,
                List.of(original), List.of(replacement), "EGP", ORDER, null);
        assertThat(exchange.eventKey()).isEqualTo("ExchangeDelivered:" + SHIPMENT);
        assertThatThrownBy(() -> new ExchangeDelivered(SHIPMENT, "NE7204107825", NILE, ON, 16_000, List.of(original),
                List.of(replacement), "EGP", ORDER, null)).hasMessageContaining("does not balance");
        assertThatThrownBy(() -> new ExchangeDelivered(SHIPMENT, "NE7204107825", NILE, ON, -8_000,
                List.of(replacement), List.of(original), "EGP", ORDER, null))
                .as("a cheaper replacement is a customer refund (R2)").hasMessageContaining("negative");

        ReturnPickupRefundPaidByCourier pickup = new ReturnPickupRefundPaidByCourier(SHIPMENT, "NE7204107999", NILE, ON,
                24_900, List.of(original), "EGP", ORDER, null);
        assertThat(pickup.eventKey()).isEqualTo("ReturnPickupRefund:" + SHIPMENT);
        assertThatThrownBy(() -> new ReturnPickupRefundPaidByCourier(SHIPMENT, "NE7204107999", NILE, ON, 27_900,
                List.of(original), "EGP", ORDER, null)).hasMessageContaining("returned lines");

        assertThat(new CashCollected(SHIPMENT, "NE7204108120", ORDER, ON, 599_500, "EGP", NILE).documentDate())
                .isEqualTo(ON);
        assertThatThrownBy(() -> new CashCollected(SHIPMENT, "NE7204108120", ORDER, ON, 0, "EGP", NILE))
                .hasMessageContaining("positive");
        assertThat(new RefusalFeeCollected(SHIPMENT, "NE7204109289", NILE, ON, 5_000, 4_386, 614, "EGP", "EG-VAT-14",
                ORDER).eventKey()).isEqualTo("RefusalFeeCollected:" + SHIPMENT);
    }

    @Test
    void thePayloadMembersAreTheSpecMembers() {
        JsonNode json = JsonMapper.builder().build().valueToTree(delivered());

        assertThat(json.propertyNames()).containsExactlyInAnyOrder("shipmentId", "awb", "orderId", "orderNumber",
                "providerPartyId", "deliveredOn", "codFinalMinor", "lines", "shippingGrossMinor", "shippingNetMinor",
                "shippingVatMinor", "currency", "depositAppliedMinor", "shippingTaxCode", "prepaidMinor", "paymentMethod",
                "channel");
        assertThat(json.get("lines").get(0).propertyNames()).containsExactlyInAnyOrder("orderLineId", "sku", "qty",
                "deliveredQty", "grossMinor", "netMinor", "vatMinor", "taxCode", "costMinor");
    }
}
