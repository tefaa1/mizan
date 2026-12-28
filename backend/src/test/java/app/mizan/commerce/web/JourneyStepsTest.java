package app.mizan.commerce.web;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.commerce.MoneyState;
import app.mizan.commerce.PaymentMethod;
import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The money-journey steps (docs/spec/commerce.md 11.4) from ordered to banked, and the reference-only case. */
class JourneyStepsTest {

    static final LocalDate D = LocalDate.of(2026, 11, 5);

    static ShipmentSummary delivered(boolean referenceOnly) {
        return new ShipmentSummary(UUID.randomUUID(), "NE7204109229", ShipmentKind.FORWARD, ShipmentStatus.DELIVERED,
                MoneyState.BANKED, UUID.randomUUID(), "SB8240", null, "NILE", null, "NILE", "EGP", 73_700L, 73_700L,
                73_700L, D.minusDays(2), D, D, null, "A", referenceOnly, null);
    }

    static final MoneyJourney.OrderRef ORDER = new MoneyJourney.OrderRef(UUID.randomUUID(), "SB8240",
            D.minusDays(3), PaymentMethod.COD, 78_700, "EGP", false);

    @Test
    void aBankedDeliveryIsDoneEverywhere() {
        MoneyJourney.BusinessEventRef event = new MoneyJourney.BusinessEventRef("OrderDelivered", "OrderDelivered:x",
                "POSTED", UUID.randomUUID(), UUID.randomUUID(), "JV-0001", D, null);
        List<MoneyJourney.JournalRef> journals = List.of(
                new MoneyJourney.JournalRef(UUID.randomUUID(), "JV-0001", D, "commerce", "shipment", null, 73_700,
                        false, false),
                new MoneyJourney.JournalRef(UUID.randomUUID(), "JV-0050", D.plusDays(7), "settlement", "statement",
                        null, -73_700, false, false));
        List<MoneyJourney.OpenItemRef> items = List.of(
                new MoneyJourney.OpenItemRef("SHIPMENT:NE7204109229", "1200", "DEBIT", 0, 73_700, "EGP", D,
                        D.plusDays(7), D.plusDays(7), UUID.randomUUID()),
                new MoneyJourney.OpenItemRef("REMIT:NILE:NE-20261126", "1150", "DEBIT", 0, 500_000, "EGP",
                        D.plusDays(7), D.plusDays(9), D.plusDays(9), UUID.randomUUID()));
        List<MoneyJourney.SettlementRef> settlements = List.of(new MoneyJourney.SettlementRef(UUID.randomUUID(),
                UUID.randomUUID(), "NILE:NE-20261126:1", "POSTED", "AWB", 73_700L, 73_700L, 0L, List.of()));

        List<MoneyJourney.JourneyStep> steps = JourneySteps.build(delivered(false), ORDER, null, event, journals,
                items, settlements, List.of(), Map.of("REMIT:NILE:NE-20261126", "JV-0077"));

        assertThat(steps).extracting(MoneyJourney.JourneyStep::stage, MoneyJourney.JourneyStep::state)
                .allSatisfy(t -> assertThat(t.toList().get(1)).isEqualTo(MoneyJourney.StepState.DONE));
        assertThat(steps).extracting(MoneyJourney.JourneyStep::reference)
                .containsExactly("SB8240", "NE7204109229", null, null, "JV-0001", "NILE:NE-20261126:1", "JV-0077");
        assertThat(steps.get(5).amountMinor()).isEqualTo(73_700L);
    }

    @Test
    void aReferenceOnlyShipmentSkipsTheBooks() {
        List<MoneyJourney.JourneyStep> steps = JourneySteps.build(delivered(true), ORDER, null, null, List.of(),
                List.of(), List.of(), List.of(), Map.of());

        assertThat(steps.subList(4, 7)).extracting(MoneyJourney.JourneyStep::state)
                .containsOnly(MoneyJourney.StepState.SKIPPED);
    }

    @Test
    void anOpenExceptionFollowsTheBooks() {
        MoneyJourney.ExceptionRef ex = new MoneyJourney.ExceptionRef(UUID.randomUUID(), "SHORT_COLLECTION",
                "IN_CLAIM", 20_000, 20_000, 0, 0, D.plusDays(8), D.plusDays(20), UUID.randomUUID());
        List<MoneyJourney.JourneyStep> steps = JourneySteps.build(delivered(false), ORDER, null,
                new MoneyJourney.BusinessEventRef("OrderDelivered", "k", "PENDING", null, null, null, null, null),
                List.of(), List.of(), List.of(), List.of(ex), Map.of());

        assertThat(steps).extracting(MoneyJourney.JourneyStep::stage).endsWith(MoneyJourney.JourneyStage.EXCEPTION,
                MoneyJourney.JourneyStage.CLAIMED);
        assertThat(steps.get(4).state()).isEqualTo(MoneyJourney.StepState.CURRENT);
        assertThat(steps.get(5).state()).isEqualTo(MoneyJourney.StepState.PENDING);
    }
}
