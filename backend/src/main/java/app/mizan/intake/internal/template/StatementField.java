package app.mizan.intake.internal.template;

/**
 * Statement-level values a template reads with a {@link ValueSource} ({@link TemplateDsl#statement()}). Missing ones
 * are derived (docs/spec/intake.md section 6.6): STATEMENT_DATE = PERIOD_END; PERIOD_START/PERIOD_END = the earliest
 * and latest line date; STATEMENT_REF = {@code ACCOUNT_REF:PERIOD_START..PERIOD_END} for BANK; CURRENCY = the
 * template's currency, else the entity's functional currency; COUNTERPARTY_CODE = the template's counterparty, else
 * the upload hint.
 */
public enum StatementField {
    STATEMENT_REF(ValueType.TEXT),
    STATEMENT_DATE(ValueType.DATE),
    PERIOD_START(ValueType.DATE),
    PERIOD_END(ValueType.DATE),
    /** Bank account number or IBAN as printed (BANK). */
    ACCOUNT_REF(ValueType.TEXT),
    CURRENCY(ValueType.CODE),
    /** BANK: opening balance (also an input of tier 1). */
    OPENING_BALANCE(ValueType.AMOUNT),
    /** BANK: closing balance (also an input of tier 1). */
    CLOSING_BALANCE(ValueType.AMOUNT),
    /** Party code of the counterparty when the layout names it (e.g. a provider_code column). */
    COUNTERPARTY_CODE(ValueType.CODE);

    private final ValueType type;

    StatementField(ValueType type) {
        this.type = type;
    }

    public ValueType type() {
        return type;
    }
}
