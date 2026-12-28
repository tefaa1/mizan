package app.mizan.commerce.sync;

import static app.mizan.commerce.sync.ShipmentFixtures.CAIRO;
import static app.mizan.commerce.sync.ShipmentFixtures.at;
import static app.mizan.commerce.sync.ShipmentFixtures.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.commerce.PaymentMethod;
import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.support.CommerceRejected;
import app.mizan.commerce.sync.History.CodEntry;
import app.mizan.commerce.sync.History.StatusEntry;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratedWorld.WebhookEvent;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.WorldGenerator;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** COD history derivation (7.3), its JSON form, and the store and courier parsers on generated webhooks. */
class HistoryAndParsersTest {

    static GeneratedWorld world;

    @BeforeAll
    static void generate() {
        world = WorldGenerator.generate(GeneratorConfig.defaults());
    }

    @Test
    void codChangesBeforeOutForDeliveryDecideTheExpectedCod() {
        List<StatusEntry> statuses = List.of(status(1, "IN_TRANSIT", at(3, 10), 77_700L),
                status(3, "OUT_FOR_DELIVERY", at(5, 9), 72_700L));
        List<CodEntry> explicit = List.of(new CodEntry(2, "COURIER_DASHBOARD", 77_700, 72_700, at(4, 10), "edit",
                "p#2"), new CodEntry(5, "COURIER_DASHBOARD", 72_700, 70_000, at(5, 12), "late edit", "p#5"));

        List<CodEntry> rebuilt = History.rebuild(77_700L, explicit, statuses);

        assertThat(rebuilt).extracting(CodEntry::seq).containsExactly(2, 5);
        assertThat(History.expectedCod(77_700L, rebuilt, 3, 6)).isEqualTo(72_700L);
        assertThat(History.expectedCod(77_700L, rebuilt, null, null)).isEqualTo(70_000L);
        assertThat(History.beforeOutForDelivery(3, 3, 6)).isTrue();
        assertThat(History.beforeOutForDelivery(5, 3, 6)).isFalse();
        assertThat(History.beforeOutForDelivery(5, null, 6)).isTrue();
        assertThat(History.missingSequences(6, statuses, rebuilt)).containsExactly(4, 6);

        // without the explicit change, the status event's COD adds a derived entry
        List<CodEntry> derived = History.rebuild(77_700L, List.of(), statuses);
        assertThat(derived).singleElement().satisfies(e -> {
            assertThat(e.seq()).isEqualTo(3);
            assertThat(e.source()).isEqualTo(History.STATUS_EVENT);
            assertThat(e.derived()).isTrue();
        });
        assertThat(History.missingSequences(3, statuses, derived)).containsExactly(2);
    }

    @Test
    void historiesSurviveTheirJsonForm() {
        StatusEntry entry = ShipmentFixtures.delivered(4, at(5, 15), 72_700, 1).withApplied(true, null);
        List<StatusEntry> back = History.statusFrom(History.statusJson(List.of(entry)));
        assertThat(back).containsExactly(entry);
        CodEntry cod = new CodEntry(2, "COURIER_DASHBOARD", 77_700, 72_700, at(4, 10), "edit", "p#2");
        assertThat(History.codFrom(History.codJson(List.of(cod)))).containsExactly(cod);
    }

    @Test
    void theCourierParserReadsAGeneratedStatusEvent() {
        WebhookEvent last = world.webhooks().stream()
                .filter(e -> e.topic().equals("shipments/status") && e.body().path("awb").asString()
                        .equals("NE7204109219"))
                .reduce((a, b) -> b).orElseThrow();

        CourierEvent.Status s = CourierEvent.status(last.body());

        assertThat(s.awbNormalized()).isEqualTo("NE7204109219");
        assertThat(s.kind()).isEqualTo(ShipmentKind.FORWARD);
        assertThat(s.providerCode()).isEqualTo("NILE");
        assertThat(s.status()).isEqualTo("PARTIALLY_DELIVERED");
        assertThat(s.collectedCodMinor()).isNotNull();
        assertThat(s.lines()).isNotEmpty().allMatch(l -> l.deliveredQuantity() != null);
        assertThat(s.occurredAt().atZone(CAIRO).getMonthValue()).isEqualTo(11);

        ObjectNode broken = last.body().deepCopy();
        broken.remove("awb");
        assertThatThrownBy(() -> CourierEvent.status(broken)).isInstanceOf(CommerceRejected.class);
    }

    @Test
    void theStoreParserReadsAGeneratedOrderWithItsTaxLines() {
        JsonNode body = world.webhooks().stream().filter(e -> e.topic().equals("orders/create")).findFirst()
                .orElseThrow().body();

        ShopifyOrder o = ShopifyOrder.parse(body, CAIRO, (rate, on) -> rate == 1400 ? "EG-VAT-14" : "EG-EXEMPT");

        assertThat(o.currency()).isEqualTo("EGP");
        assertThat(o.totalMinor()).isEqualTo(o.subtotalMinor() + o.shippingGrossMinor());
        assertThat(o.lines()).isNotEmpty().allSatisfy(l -> {
            assertThat(l.vatRateBp()).isEqualTo(1400);
            assertThat(l.taxCode()).isEqualTo("EG-VAT-14");
            assertThat(l.vatMinor()).isEqualTo(Pricing.vatInGross(l.grossMinor(), 1400));
        });
        assertThat(o.lines().stream().mapToLong(ShopifyOrder.Line::grossMinor).sum()).isEqualTo(o.subtotalMinor());
        assertThat(o.paymentMethod()).isIn(PaymentMethod.COD, PaymentMethod.PREPAID);
        assertThat(o.orderedOn()).isAfterOrEqualTo(GeneratorConfig.CUT_OVER);
        assertThat(o.customer().label()).doesNotContain(o.customer().name() == null ? "?" : o.customer().name());

        ObjectNode tampered = (ObjectNode) body.deepCopy();
        tampered.put("total_price", "1.00");
        assertThatThrownBy(() -> ShopifyOrder.parse(tampered, CAIRO, (rate, on) -> "EG-VAT-14"))
                .isInstanceOf(CommerceRejected.class)
                .satisfies(e -> assertThat(((CommerceRejected) e).code()).isEqualTo("amounts_do_not_add_up"));
    }
}
