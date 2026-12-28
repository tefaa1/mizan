package app.mizan.ledger;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The business event types of R1 (SPEC 4.3) and their keys. Each type is posted by the entity's ACTIVE STANDARD
 * ruleset (EG system ruleset), except {@link #GO_LIVE_APPROVED}, which the OPENING ruleset posts.
 */
public final class BusinessEventTypes {

    /** commerce: a forward shipment delivered (COD revenue at delivery), key {@code OrderDelivered:{shipmentId}}. */
    public static final String ORDER_DELIVERED = "OrderDelivered";
    /** commerce: part of a shipment delivered, key {@code PartialDelivery:{shipmentId}}. */
    public static final String PARTIAL_DELIVERY = "PartialDelivery";
    /** commerce: a refused parcel's refusal fee collected, key {@code RefusalFeeCollected:{shipmentId}}. */
    public static final String REFUSAL_FEE_COLLECTED = "RefusalFeeCollected";
    /** commerce: an exchange delivered, key {@code ExchangeDelivered:{shipmentId}}. */
    public static final String EXCHANGE_DELIVERED = "ExchangeDelivered";
    /** commerce: a return pickup whose refund the courier paid, key {@code ReturnPickupRefund:{shipmentId}}. */
    public static final String RETURN_PICKUP_REFUND_PAID_BY_COURIER = "ReturnPickupRefundPaidByCourier";
    /** commerce: a cash-collection shipment collected, key {@code CashCollected:{shipmentId}}. */
    public static final String CASH_COLLECTED = "CashCollected";
    /** settlement: a remittance statement verified, key {@code RemittanceVerified:{statementId}}. */
    public static final String REMITTANCE_VERIFIED = "RemittanceVerified";
    /** settlement: a statement revision's deltas, key {@code StatementRevised:{statementId}}. */
    public static final String STATEMENT_REVISED = "StatementRevised";
    /** banking: a match group approved, key {@code BankLineMatched:{matchGroupId}}. */
    public static final String BANK_LINE_MATCHED = "BankLineMatched";
    /** banking: a match reversed (reverses the BankLineMatched journal), key {@code BankMatchReversed:{matchGroupId}}. */
    public static final String BANK_MATCH_REVERSED = "BankMatchReversed";
    /** banking: a bank line categorized, key {@code BankLineCategorized:{bankLineId}}. */
    public static final String BANK_LINE_CATEGORIZED = "BankLineCategorized";
    /** disputes: a recovery recorded and allocated, key {@code ClaimRecovered:{recoveryId}}. */
    public static final String CLAIM_RECOVERED = "ClaimRecovered";
    /** disputes: a write-off approved, key {@code WriteOffApproved:{exceptionId}}. */
    public static final String WRITE_OFF_APPROVED = "WriteOffApproved";
    /** ledger: the go-live approved (payload {@link GoLiveApproved}), key {@code GoLiveApproved:{entityId}}. */
    public static final String GO_LIVE_APPROVED = "GoLiveApproved";

    /** Every R1 event type, in SPEC 4.3 order. */
    public static final List<String> R1 = List.of(ORDER_DELIVERED, PARTIAL_DELIVERY, REFUSAL_FEE_COLLECTED,
            EXCHANGE_DELIVERED, RETURN_PICKUP_REFUND_PAID_BY_COURIER, CASH_COLLECTED, REMITTANCE_VERIFIED,
            STATEMENT_REVISED, BANK_LINE_MATCHED, BANK_MATCH_REVERSED, BANK_LINE_CATEGORIZED, CLAIM_RECOVERED,
            WRITE_OFF_APPROVED, GO_LIVE_APPROVED);

    // R2 event types (r2a 4.2, r2b 4.2, r2c 4.1)
    public static final String BILL_APPROVED = "BillApproved";
    public static final String CREDIT_NOTE_APPROVED = "CreditNoteApproved";
    public static final String BILL_VOIDED = "BillVoided";
    public static final String BILL_EVIDENCE_RECEIVED = "BillEvidenceReceived";
    public static final String BILL_EVIDENCE_CANCELLED = "BillEvidenceCancelled";
    public static final String PAYMENT_RELEASED = "PaymentReleased";
    public static final String PAYMENT_FAILED = "PaymentFailed";
    public static final String ADVANCE_RETURNED = "AdvanceReturned";
    public static final String PAYROLL_IMPORTED = "PayrollImported";
    public static final String PAYROLL_SUPERSEDED = "PayrollSuperseded";
    public static final String REFUND_APPROVED = "RefundApproved";
    public static final String REFUND_CANCELLED = "RefundCancelled";
    public static final String CASH_COUNT_VARIANCE_APPROVED = "CashCountVarianceApproved";
    public static final String MANUAL_JOURNAL_APPROVED = "ManualJournalApproved";
    public static final String RECURRING_JOURNAL_POSTED = "RecurringJournalPosted";
    public static final String RECURRING_JOURNAL_REVERSED = "RecurringJournalReversed";
    public static final String EXPECTED_FEES_ACCRUED = "ExpectedFeesAccrued";
    public static final String EXPECTED_FEES_ACCRUAL_REVERSED = "ExpectedFeesAccrualReversed";
    public static final String FX_REVALUED = "FxRevalued";
    public static final String FX_REVALUATION_REVERSED = "FxRevaluationReversed";
    public static final String INVENTORY_TRUE_UP_APPROVED = "InventoryTrueUpApproved";
    public static final String FEE_INVOICE_EVIDENCED = "FeeInvoiceEvidenced";
    public static final String VAT_RETURN_LOCKED = "VatReturnLocked";
    public static final String WHT_RETURN_LOCKED = "WhtReturnLocked";
    public static final String PAYMENT_CAPTURED = "PaymentCaptured";
    public static final String GATEWAY_REFUND_ISSUED = "GatewayRefundIssued";
    public static final String WALLET_STATEMENT_VERIFIED = "WalletStatementVerified";
    public static final String PAYOUT_VERIFIED = "PayoutVerified";
    public static final String MARKETPLACE_STATEMENT_VERIFIED = "MarketplaceStatementVerified";

    /** Every R2 event type (R2a, R2b, R2c). */
    public static final List<String> R2 = List.of(BILL_APPROVED, CREDIT_NOTE_APPROVED, BILL_VOIDED, BILL_EVIDENCE_RECEIVED, BILL_EVIDENCE_CANCELLED, PAYMENT_RELEASED, PAYMENT_FAILED, ADVANCE_RETURNED, PAYROLL_IMPORTED, PAYROLL_SUPERSEDED, REFUND_APPROVED, REFUND_CANCELLED, CASH_COUNT_VARIANCE_APPROVED, MANUAL_JOURNAL_APPROVED, RECURRING_JOURNAL_POSTED, RECURRING_JOURNAL_REVERSED, EXPECTED_FEES_ACCRUED, EXPECTED_FEES_ACCRUAL_REVERSED, FX_REVALUED, FX_REVALUATION_REVERSED, INVENTORY_TRUE_UP_APPROVED, FEE_INVOICE_EVIDENCED, VAT_RETURN_LOCKED, WHT_RETURN_LOCKED, PAYMENT_CAPTURED, GATEWAY_REFUND_ISSUED, WALLET_STATEMENT_VERIFIED, PAYOUT_VERIFIED, MARKETPLACE_STATEMENT_VERIFIED);

    /** Every event type a ruleset may name (R1 then R2). */
    public static final List<String> ALL = java.util.stream.Stream.concat(R1.stream(), R2.stream()).toList();

    /** The key prefix of {@link #RETURN_PICKUP_REFUND_PAID_BY_COURIER} (SPEC 4.3 shortens it). */
    public static final String RETURN_PICKUP_REFUND_KEY_PREFIX = "ReturnPickupRefund";

    private BusinessEventTypes() {
    }

    /** The prefix of the type's event keys: the type itself, except {@code ReturnPickupRefund}. */
    public static String keyPrefix(String eventType) {
        Objects.requireNonNull(eventType, "eventType");
        return RETURN_PICKUP_REFUND_PAID_BY_COURIER.equals(eventType) ? RETURN_PICKUP_REFUND_KEY_PREFIX : eventType;
    }

    /** The event key {@code {prefix}:{id}} of an event of {@code eventType} about the aggregate {@code id}. */
    public static String key(String eventType, UUID id) {
        Objects.requireNonNull(id, "id");
        return keyPrefix(eventType) + ":" + id;
    }
}
