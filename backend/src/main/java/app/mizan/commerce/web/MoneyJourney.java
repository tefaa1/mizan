package app.mizan.commerce.web;

import app.mizan.commerce.PaymentMethod;
import app.mizan.commerce.ShipmentStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code GET /api/shipments/{id}/money-journey} (screen 6, the order money journey): where the money of one shipment
 * went, from the order to the bank. Every amount is minor units of {@code shipment.currency}. The ledger, settlement and
 * dispute parts are read from those modules' views ({@code ledger.v_business_event}, {@code v_journal},
 * {@code v_posting}, {@code v_open_item}, {@code settlement.v_settlement_line}, {@code disputes.v_exception}) and are
 * empty lists (or {@code null}) where nothing exists yet.
 *
 * @param openItemKey    the Cash-at-courier open-item key {@code SHIPMENT:{awb}}
 * @param steps          the journey as ordered steps for the timeline (docs/spec/commerce.md 11.4)
 * @param hops           the ledger hops of the money, followed through open-item keys (r2c 7.6)
 * @param businessEvent  the event commerce submitted for the final state; {@code null} when the state posts nothing
 * @param journals       journals with a posting on {@code openItemKey}, by document date
 * @param openItems      the shipment's item and the remittance in-transit item(s) that cleared it
 */
public record MoneyJourney(
        @NotNull ShipmentSummary shipment,
        @NotNull OrderRef order,
        @NotBlank String openItemKey,
        Long initialCodMinor,
        Long refusalFeeMinor,
        String returnReason,
        @NotNull List<JourneyStep> steps,
        @NotNull List<JourneyHop> hops,
        @NotNull List<ShipmentLineDto> lines,
        @NotNull List<CodChangeDto> codChanges,
        @NotNull List<StatusEventDto> timeline,
        BusinessEventRef businessEvent,
        @NotNull List<JournalRef> journals,
        @NotNull List<OpenItemRef> openItems,
        @NotNull List<SettlementRef> settlements,
        @NotNull List<ExceptionRef> exceptions) {

    /** Stage of a journey step. */
    public enum JourneyStage {
        ORDERED, PICKED_UP, OUT_FOR_DELIVERY, DELIVERED, PARTIALLY_DELIVERED, RETURNED, LOST, POSTED, REMITTED, BANKED,
        EXCEPTION, CLAIMED, RECOVERED, WRITTEN_OFF, EXPIRED
    }

    /** State of a journey step: done, the current one, still ahead, or not applicable to this shipment. */
    public enum StepState {
        DONE, CURRENT, PENDING, SKIPPED
    }

    /**
     * One step of the journey. {@code reference} names the evidence (journal number, statement key, bank reference,
     * claim number); {@code amountMinor} is the money that moved at the step, signed from the merchant's view.
     */
    public record JourneyStep(
            @NotNull JourneyStage stage,
            @NotNull StepState state,
            LocalDate on,
            Long amountMinor,
            String reference,
            String detail) {
    }

    /** State of a hop: its journal exists, or not yet. */
    public enum HopState {
        DONE, PENDING
    }

    /**
     * One hop of the money through the ledger (docs/spec/r2c.md 7.6). {@code kind}: DELIVERY, STATEMENT,
     * WALLET_CREDIT, CAPTURE, PAYOUT or BANK; {@code reference} is the business key the hop is known by.
     */
    public record JourneyHop(
            @NotBlank String kind,
            @NotNull HopState state,
            LocalDate on,
            Long amountMinor,
            String openItemKey,
            UUID journalId,
            String journalNumber,
            String reference) {

        static JourneyHop pending(String kind) {
            return new JourneyHop(kind, HopState.PENDING, null, null, null, null, null, null);
        }
    }

    /** The order of the shipment. */
    public record OrderRef(
            @NotNull UUID id,
            @NotBlank String orderNumber,
            @NotNull LocalDate orderedOn,
            @NotNull PaymentMethod paymentMethod,
            @PositiveOrZero long totalMinor,
            @NotNull @Pattern(regexp = "^[A-Z]{3}$") String currency,
            boolean referenceOnly) {
    }

    /**
     * A shipment line. OUT = to the customer, BACK = collected back. {@code deliveredGrossMinor} (after
     * {@code concessionMinor}) is what posted; the delivered amounts are {@code null} before the final event.
     */
    public record ShipmentLineDto(
            @NotNull UUID id,
            @Positive int lineNo,
            @NotNull @Pattern(regexp = "^(OUT|BACK)$") String direction,
            UUID orderLineId,
            @NotBlank String sku,
            @Positive int qty,
            @PositiveOrZero Integer deliveredQty,
            @PositiveOrZero long grossMinor,
            long concessionMinor,
            @PositiveOrZero Long deliveredGrossMinor,
            @PositiveOrZero Long deliveredNetMinor,
            @PositiveOrZero Long deliveredVatMinor,
            String taxCode,
            @PositiveOrZero Long unitCostMinor,
            @PositiveOrZero Long costMinor) {
    }

    /** A COD change; only changes before out-for-delivery explain a lower collection. */
    public record CodChangeDto(
            @Positive int seq,
            @NotBlank String source,
            long oldMinor,
            long newMinor,
            @NotNull Instant changedAt,
            boolean beforeOutForDelivery,
            String reason) {
    }

    /** A courier status event; {@code applied = false} for a late or contradicting event kept for the record. */
    public record StatusEventDto(
            @Positive int seq,
            @NotNull ShipmentStatus status,
            @NotNull Instant occurredAt,
            Long codAmountMinor,
            boolean applied) {
    }

    /**
     * The business event of the shipment in the ledger. {@code status}: PENDING, POSTED or FAILED as in
     * {@code ledger.v_business_event}, or NOT_SUBMITTED while commerce has not submitted it (waiting for a sequence gap).
     */
    public record BusinessEventRef(
            @NotBlank String eventType,
            @NotBlank String eventKey,
            @NotNull @Pattern(regexp = "^(NOT_SUBMITTED|PENDING|POSTED|FAILED)$") String status,
            UUID businessEventId,
            UUID journalId,
            String journalNumber,
            LocalDate documentDate,
            String lastError) {
    }

    /** A journal that moved the shipment's item; {@code itemAmountMinor} is its signed effect on it (+ = debit). */
    public record JournalRef(
            @NotNull UUID id,
            String number,
            @NotNull LocalDate documentDate,
            @NotBlank String sourceModule,
            @NotBlank String sourceType,
            String description,
            long itemAmountMinor,
            boolean late,
            boolean reversed) {
    }

    /**
     * A ledger open item ({@code ledger.v_open_item}); {@code balanceMinor} is signed, + = debit. {@code id} is the
     * item's id in the ledger (added after the contract phase).
     */
    public record OpenItemRef(
            @NotBlank String itemKey,
            @NotBlank String accountCode,
            @NotNull @Pattern(regexp = "^(DEBIT|CREDIT)$") String side,
            long balanceMinor,
            long originalMinor,
            @NotNull @Pattern(regexp = "^[A-Z]{3}$") String currency,
            @NotNull LocalDate openedOn,
            LocalDate lastMovementOn,
            LocalDate closedOn,
            UUID id) {
    }

    /** A remittance statement line matched to the shipment ({@code settlement.v_settlement_line}). */
    public record SettlementRef(
            @NotNull UUID settlementLineId,
            @NotNull UUID statementId,
            String statementKey,
            @NotBlank String status,
            String matchMethod,
            Long codCollectedMinor,
            Long expectedCodMinor,
            Long varianceMinor,
            @NotNull List<String> exceptionTypes) {
    }

    /** An exception raised on the shipment ({@code disputes.v_exception}). */
    public record ExceptionRef(
            @NotNull UUID id,
            @NotBlank String type,
            @NotBlank String state,
            long exposureMinor,
            long claimableMinor,
            long recoveredMinor,
            long writtenOffMinor,
            @NotNull LocalDate triggerDate,
            LocalDate deadlineDate,
            UUID claimId) {
    }
}
