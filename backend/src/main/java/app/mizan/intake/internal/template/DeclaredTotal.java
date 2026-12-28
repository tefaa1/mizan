package app.mizan.intake.internal.template;

/**
 * Totals a footer or summary declares ({@link TemplateDsl#totals()}); tier 1 of the oracle compares each with the
 * same total computed from the lines (docs/spec/intake.md section 5). Amount totals are minor units of the statement
 * currency, LINE_COUNT is a count.
 */
public enum DeclaredTotal {
    LINE_COUNT(ValueType.INTEGER),
    /** REMITTANCE: sum of COD collected. */
    COD_TOTAL(ValueType.AMOUNT),
    /** REMITTANCE: sum of all fees net of VAT. */
    FEES_TOTAL(ValueType.AMOUNT),
    DELIVERY_FEE_TOTAL(ValueType.AMOUNT),
    COD_FEE_TOTAL(ValueType.AMOUNT),
    RETURN_FEE_TOTAL(ValueType.AMOUNT),
    REFUSAL_FEE_TOTAL(ValueType.AMOUNT),
    WEIGHT_SURCHARGE_TOTAL(ValueType.AMOUNT),
    OTHER_FEE_TOTAL(ValueType.AMOUNT),
    /** REMITTANCE: sum of VAT. */
    VAT_TOTAL(ValueType.AMOUNT),
    /** REMITTANCE: sum of net payable (the declared net of the statement). */
    NET_TOTAL(ValueType.AMOUNT),
    /** BANK and OPENING_TB: sum of debits (positive). */
    DEBIT_TOTAL(ValueType.AMOUNT),
    /** BANK and OPENING_TB: sum of credits (positive). */
    CREDIT_TOTAL(ValueType.AMOUNT),
    /** COURIER_RESPONSE: sum of claimed amounts. */
    CLAIMED_TOTAL(ValueType.AMOUNT),
    /** COURIER_RESPONSE: sum of accepted amounts (the declared net). */
    ACCEPTED_TOTAL(ValueType.AMOUNT);

    private final ValueType type;

    DeclaredTotal(ValueType type) {
        this.type = type;
    }

    public ValueType type() {
        return type;
    }
}
