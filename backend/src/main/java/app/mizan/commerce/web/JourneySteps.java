package app.mizan.commerce.web;

import app.mizan.commerce.ShipmentStatus;
import app.mizan.commerce.web.MoneyJourney.BusinessEventRef;
import app.mizan.commerce.web.MoneyJourney.ExceptionRef;
import app.mizan.commerce.web.MoneyJourney.JournalRef;
import app.mizan.commerce.web.MoneyJourney.JourneyStage;
import app.mizan.commerce.web.MoneyJourney.JourneyStep;
import app.mizan.commerce.web.MoneyJourney.OpenItemRef;
import app.mizan.commerce.web.MoneyJourney.SettlementRef;
import app.mizan.commerce.web.MoneyJourney.StepState;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * The steps of the money journey (docs/spec/commerce.md 11.4): each stage is DONE, SKIPPED, or ahead; the first stage
 * ahead is CURRENT and the rest PENDING. Pure, so it is unit-tested without a database.
 */
final class JourneySteps {

    private JourneySteps() {
    }

    /** A step whose state is decided later: {@code null} state means "ahead". */
    private record Draft(JourneyStage stage, StepState state, LocalDate on, Long amountMinor, String reference,
            String detail) {
    }

    static List<JourneyStep> build(ShipmentSummary s, MoneyJourney.OrderRef order, LocalDate lostOn,
            BusinessEventRef event, List<JournalRef> journals, List<OpenItemRef> openItems,
            List<SettlementRef> settlements, List<ExceptionRef> exceptions, Map<String, String> remitClearing) {
        List<Draft> drafts = new ArrayList<>();
        boolean cancelled = s.status() == ShipmentStatus.CANCELLED;
        drafts.add(new Draft(JourneyStage.ORDERED, StepState.DONE, order.orderedOn(), order.totalMinor(),
                order.orderNumber(), null));
        drafts.add(s.pickedUpOn() != null
                ? new Draft(JourneyStage.PICKED_UP, StepState.DONE, s.pickedUpOn(), null, s.awb(), null)
                : new Draft(JourneyStage.PICKED_UP, cancelled ? StepState.SKIPPED : null, null, null, s.awb(), null));
        boolean finalOrLost = s.status().isFinal() || s.status() == ShipmentStatus.LOST;
        if (s.outForDeliveryOn() != null) {
            drafts.add(new Draft(JourneyStage.OUT_FOR_DELIVERY, StepState.DONE, s.outForDeliveryOn(),
                    s.expectedCodMinor(), null, null));
        } else {
            drafts.add(new Draft(JourneyStage.OUT_FOR_DELIVERY, cancelled || finalOrLost ? StepState.SKIPPED : null,
                    null, s.expectedCodMinor(), null, null));
        }
        switch (s.status()) {
            case DELIVERED -> drafts.add(new Draft(JourneyStage.DELIVERED, StepState.DONE, s.deliveredOn(),
                    s.codDueMinor(), null, null));
            case PARTIALLY_DELIVERED -> drafts.add(new Draft(JourneyStage.PARTIALLY_DELIVERED, StepState.DONE,
                    s.deliveredOn(), s.codDueMinor(), null, null));
            case RETURNED -> drafts.add(new Draft(JourneyStage.RETURNED, StepState.DONE, s.returnedOn(),
                    s.codDueMinor(), null, null));
            case LOST -> drafts.add(new Draft(JourneyStage.LOST, StepState.DONE, lostOn, s.expectedCodMinor(), null,
                    null));
            case CANCELLED -> drafts.add(new Draft(JourneyStage.DELIVERED, StepState.SKIPPED, null, null, null,
                    "cancelled"));
            default -> drafts.add(new Draft(JourneyStage.DELIVERED, null, null, s.expectedCodMinor(), null, null));
        }
        boolean postsNothing = s.referenceOnly() || cancelled
                || (s.status().isFinal() && event == null);
        if (postsNothing) {
            String why = s.referenceOnly() ? "reference-only" : cancelled ? "cancelled" : "nothing to post";
            drafts.add(new Draft(JourneyStage.POSTED, StepState.SKIPPED, null, null, null, why));
            drafts.add(new Draft(JourneyStage.REMITTED, StepState.SKIPPED, null, null, null, why));
            drafts.add(new Draft(JourneyStage.BANKED, StepState.SKIPPED, null, null, null, why));
        } else {
            boolean posted = event != null && "POSTED".equals(event.status());
            drafts.add(posted
                    ? new Draft(JourneyStage.POSTED, StepState.DONE, event.documentDate(), s.codDueMinor(),
                    event.journalNumber(), null)
                    : new Draft(JourneyStage.POSTED, null, null, null, null,
                    event == null ? null : event.status()));
            OpenItemRef item = openItems.stream().filter(i -> i.itemKey().startsWith("SHIPMENT:")).findFirst()
                    .orElse(null);
            List<JournalRef> credits = journals.stream()
                    .filter(j -> j.itemAmountMinor() < 0 && !j.reversed() && !"commerce".equals(j.sourceModule()))
                    .toList();
            if (!credits.isEmpty()) {
                JournalRef last = credits.getLast();
                long amount = -credits.stream().mapToLong(JournalRef::itemAmountMinor).sum();
                String reference = settlements.stream().map(SettlementRef::statementKey)
                        .filter(k -> k != null).reduce((a, b) -> b).orElse(last.number());
                drafts.add(new Draft(JourneyStage.REMITTED, StepState.DONE, last.documentDate(), amount, reference,
                        item != null && item.closedOn() == null ? "partly remitted" : null));
            } else {
                drafts.add(new Draft(JourneyStage.REMITTED, null, null, null, null, null));
            }
            List<OpenItemRef> remits = openItems.stream().filter(i -> i.itemKey().startsWith("REMIT:")).toList();
            if (!remits.isEmpty() && remits.stream().allMatch(i -> i.closedOn() != null)) {
                OpenItemRef lastRemit = remits.stream().max(Comparator.comparing(OpenItemRef::closedOn)).get();
                drafts.add(new Draft(JourneyStage.BANKED, StepState.DONE, lastRemit.closedOn(),
                        -remits.stream().mapToLong(OpenItemRef::originalMinor).sum(),
                        remitClearing.getOrDefault(lastRemit.itemKey(), lastRemit.itemKey()), null));
            } else {
                drafts.add(new Draft(JourneyStage.BANKED, null, null, null, null, null));
            }
        }
        exceptions.stream().max(Comparator.comparing(ExceptionRef::triggerDate).thenComparing(ExceptionRef::id))
                .filter(e -> !"DISMISSED".equals(e.state()))
                .ifPresent(e -> {
                    drafts.add(new Draft(JourneyStage.EXCEPTION, StepState.DONE, e.triggerDate(), e.exposureMinor(),
                            e.type(), e.state()));
                    switch (e.state()) {
                        case "IN_CLAIM", "ACCEPTED", "REJECTED", "PARTIAL" -> drafts.add(new Draft(
                                JourneyStage.CLAIMED, StepState.DONE, null, e.claimableMinor(), null, e.state()));
                        case "RECOVERED" -> drafts.add(new Draft(JourneyStage.RECOVERED, StepState.DONE, null,
                                e.recoveredMinor(), null, null));
                        case "WRITTEN_OFF" -> drafts.add(new Draft(JourneyStage.WRITTEN_OFF, StepState.DONE, null,
                                -e.writtenOffMinor(), null, null));
                        case "EXPIRED" -> drafts.add(new Draft(JourneyStage.EXPIRED, StepState.DONE, e.deadlineDate(),
                                null, null, null));
                        case "WRITE_OFF_REQUESTED" -> drafts.add(new Draft(JourneyStage.WRITTEN_OFF, null, null,
                                null, null, "requested"));
                        default -> drafts.add(new Draft(JourneyStage.CLAIMED, null, null, e.claimableMinor(), null,
                                null));
                    }
                });
        List<JourneyStep> steps = new ArrayList<>();
        boolean currentGiven = false;
        for (Draft d : drafts) {
            StepState state = d.state();
            if (state == null) {
                state = currentGiven ? StepState.PENDING : StepState.CURRENT;
                currentGiven = true;
            }
            steps.add(new JourneyStep(d.stage(), state, d.on(), d.amountMinor(), d.reference(), d.detail()));
        }
        return steps;
    }
}
