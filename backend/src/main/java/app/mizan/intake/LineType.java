package app.mizan.intake;

/** Type of a statement line ({@code v_statement_line.line_type}); {@link StatementKind#lineTypes()} says which kind uses which. */
public enum LineType {

    /** REMITTANCE: one parcel (forward, exchange, return pickup or cash collection) with its COD and fees. */
    PARCEL,
    /**
     * REMITTANCE: a line not tied to one parcel, signed: a claim recovery, an offset against a provider payable, or any
     * other correction, penalty or deduction ({@link AdjustmentKind}).
     */
    ADJUSTMENT,
    /** BANK: money in (amount positive). */
    CREDIT,
    /** BANK: money out (amount negative). */
    DEBIT,
    /** COURIER_RESPONSE: the courier's decision on one claimed AWB. */
    RESPONSE,
    /** OPENING_TB: one account of the opening trial balance. */
    TB,
    /** OPENING_ITEMS: cash at courier for one delivered parcel ({@link OpenItemType#PENDING_COD}). */
    PENDING_COD,
    /** OPENING_ITEMS: a remittance statement not yet paid into the bank. */
    REMITTANCE_IN_TRANSIT,
    /** OPENING_ITEMS: an amount owed to a provider (negative). */
    PROVIDER_PAYABLE,
    /** OPENING_ITEMS: a bank or cash account balance. */
    BANK_BALANCE,

    // R2 kinds (docs/spec/r2a.md 2.8, r2b.md 3.5, r2c.md 3.3)
    COUNT,
    PAYROLL,
    BALANCE,
    STOCK,
    DOCUMENT,
    SPEND,
    COD_CREDIT,
    PAYMENT_CREDIT,
    FEE,
    PAYOUT,
    CARRY_FORWARD_DEFICIT,
    CAPTURE,
    REFUND,
    CHARGEBACK,
    CHARGEBACK_REVERSAL,
    CHARGEBACK_FEE,
    SALE,
    RETURN,
    REIMBURSEMENT,
    RESERVE_HELD,
    RESERVE_RELEASED,
    CARRY_FORWARD
}
