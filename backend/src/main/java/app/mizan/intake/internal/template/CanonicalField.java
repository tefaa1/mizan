package app.mizan.intake.internal.template;

import static app.mizan.intake.StatementKind.BANK;
import static app.mizan.intake.StatementKind.COURIER_RESPONSE;
import static app.mizan.intake.StatementKind.OPENING_ITEMS;
import static app.mizan.intake.StatementKind.OPENING_TB;
import static app.mizan.intake.StatementKind.REMITTANCE;
import static app.mizan.intake.StatementKind.AD_SPEND;
import static app.mizan.intake.StatementKind.BALANCE_REPORT;
import static app.mizan.intake.StatementKind.CARD;
import static app.mizan.intake.StatementKind.CASH_COUNT;
import static app.mizan.intake.StatementKind.ISSUED_DOCUMENTS;
import static app.mizan.intake.StatementKind.MARKETPLACE;
import static app.mizan.intake.StatementKind.PAYOUT;
import static app.mizan.intake.StatementKind.PAYROLL;
import static app.mizan.intake.StatementKind.STOCK_SNAPSHOT;
import static app.mizan.intake.StatementKind.WALLET;

import app.mizan.intake.StatementKind;
import java.util.EnumSet;
import java.util.Set;

/**
 * Line-level fields a column can be bound to ({@link TemplateDsl.ColumnBinding#field()}), with the kinds that use
 * them and how their cells are read. Codes ({@link ValueType#CODE}) go through the template's value map: STATUS to
 * {@code RemittanceStatus} (or RETURNED_REFUSED, RETURNED_UNREACHABLE), RETURN_REASON to {@code ReturnReason},
 * ADJUSTMENT_KIND to {@code AdjustmentKind}, LINE_TYPE to {@code LineType},
 * DECISION to {@code ResponseDecision}, ITEM_TYPE to {@code OpenItemType}.
 */
public enum CanonicalField {

    // REMITTANCE (AWB and ORDER_NUMBER also in other kinds)
    AWB(ValueType.TEXT, REMITTANCE, COURIER_RESPONSE, OPENING_ITEMS, BALANCE_REPORT, WALLET),
    ORDER_NUMBER(ValueType.TEXT, REMITTANCE, OPENING_ITEMS, BALANCE_REPORT, ISSUED_DOCUMENTS, WALLET, PAYOUT,
            MARKETPLACE),
    CARRIER_CODE(ValueType.CODE, REMITTANCE, WALLET),
    EVENT_DATE(ValueType.DATE, REMITTANCE, BALANCE_REPORT, WALLET, PAYOUT, MARKETPLACE, AD_SPEND, STOCK_SNAPSHOT),
    STATUS(ValueType.CODE, REMITTANCE),
    RETURN_REASON(ValueType.CODE, REMITTANCE),
    LINE_TYPE(ValueType.CODE, REMITTANCE, WALLET, PAYOUT, MARKETPLACE),
    ADJUSTMENT_KIND(ValueType.CODE, REMITTANCE),
    OPEN_ITEM_KEY(ValueType.TEXT, REMITTANCE, OPENING_ITEMS),
    WEIGHT(ValueType.DECIMAL, REMITTANCE),
    ZONE(ValueType.TEXT, REMITTANCE),
    COD_AMOUNT(ValueType.AMOUNT, REMITTANCE),
    DELIVERY_FEE(ValueType.AMOUNT, REMITTANCE),
    COD_FEE(ValueType.AMOUNT, REMITTANCE),
    RETURN_FEE(ValueType.AMOUNT, REMITTANCE),
    REFUSAL_FEE(ValueType.AMOUNT, REMITTANCE),
    WEIGHT_SURCHARGE(ValueType.AMOUNT, REMITTANCE),
    OTHER_FEE(ValueType.AMOUNT, REMITTANCE),
    VAT(ValueType.AMOUNT, REMITTANCE, ISSUED_DOCUMENTS, WALLET),
    NET_AMOUNT(ValueType.AMOUNT, REMITTANCE, PAYROLL, ISSUED_DOCUMENTS, WALLET, PAYOUT),

    // BANK
    BOOKING_DATE(ValueType.DATE, BANK, CARD),
    VALUE_DATE(ValueType.DATE, BANK, CARD),
    AMOUNT(ValueType.AMOUNT, BANK, OPENING_ITEMS, CARD, BALANCE_REPORT, AD_SPEND, WALLET, MARKETPLACE),
    DEBIT(ValueType.AMOUNT, BANK, OPENING_TB, CARD),
    CREDIT(ValueType.AMOUNT, BANK, OPENING_TB, CARD),
    BALANCE_AFTER(ValueType.AMOUNT, BANK, WALLET),
    BANK_REFERENCE(ValueType.TEXT, BANK),
    TRANSACTION_CODE(ValueType.CODE, BANK),
    /** BANK: the customer reference; REMITTANCE: the reference an ADJUSTMENT cites. */
    REFERENCE(ValueType.TEXT, REMITTANCE, BANK, CARD, PAYOUT, MARKETPLACE),

    // shared
    DESCRIPTION(ValueType.TEXT, REMITTANCE, BANK, COURIER_RESPONSE, CARD, BALANCE_REPORT),
    CURRENCY(ValueType.CODE, REMITTANCE, BANK, COURIER_RESPONSE, OPENING_TB, OPENING_ITEMS, CARD, CASH_COUNT,
            PAYROLL, BALANCE_REPORT, ISSUED_DOCUMENTS, AD_SPEND, WALLET, PAYOUT, MARKETPLACE),

    // COURIER_RESPONSE
    TICKET(ValueType.TEXT, COURIER_RESPONSE),
    CLAIM_NUMBER(ValueType.TEXT, COURIER_RESPONSE),
    DECISION(ValueType.CODE, COURIER_RESPONSE),
    REASON_CODE(ValueType.CODE, COURIER_RESPONSE),
    CLAIMED_AMOUNT(ValueType.AMOUNT, COURIER_RESPONSE),
    ACCEPTED_AMOUNT(ValueType.AMOUNT, COURIER_RESPONSE),
    RESPONSE_DATE(ValueType.DATE, COURIER_RESPONSE),

    // OPENING_TB and OPENING_ITEMS
    ACCOUNT_CODE(ValueType.CODE, OPENING_TB, OPENING_ITEMS),
    ACCOUNT_NAME(ValueType.TEXT, OPENING_TB),
    ITEM_TYPE(ValueType.CODE, OPENING_ITEMS),
    PROVIDER_CODE(ValueType.CODE, OPENING_ITEMS),
    ITEM_STATEMENT_REF(ValueType.TEXT, OPENING_ITEMS),
    ITEM_PERIOD_START(ValueType.DATE, OPENING_ITEMS),
    ITEM_PERIOD_END(ValueType.DATE, OPENING_ITEMS),
    ITEM_DATE(ValueType.DATE, OPENING_ITEMS),
    MONEY_ACCOUNT_CODE(ValueType.CODE, OPENING_ITEMS, CASH_COUNT),
    BANK_NAME(ValueType.TEXT, OPENING_ITEMS),

    // R2 kinds (docs/spec/r2a.md 2.8, r2b.md 3.5, r2c.md 3.3)
    ORIGINAL_AMOUNT(ValueType.AMOUNT, CARD),
    ORIGINAL_CURRENCY(ValueType.CODE, CARD),
    DENOMINATION(ValueType.INTEGER, CASH_COUNT),
    QUANTITY(ValueType.INTEGER, CASH_COUNT, MARKETPLACE),
    COUNTED_AT(ValueType.TEXT, CASH_COUNT),
    COST_CENTER(ValueType.TEXT, PAYROLL),
    HEADCOUNT(ValueType.INTEGER, PAYROLL),
    GROSS_AMOUNT(ValueType.AMOUNT, PAYROLL, PAYOUT, MARKETPLACE),
    EMPLOYEE_SI(ValueType.AMOUNT, PAYROLL),
    EMPLOYER_SI(ValueType.AMOUNT, PAYROLL),
    SALARY_TAX(ValueType.AMOUNT, PAYROLL),
    PAY_DATE(ValueType.DATE, PAYROLL),
    STATUS_TEXT(ValueType.TEXT, BALANCE_REPORT, ISSUED_DOCUMENTS),
    SKU(ValueType.TEXT, STOCK_SNAPSHOT, MARKETPLACE),
    LOCATION(ValueType.TEXT, STOCK_SNAPSHOT),
    QTY_ON_HAND(ValueType.INTEGER, STOCK_SNAPSHOT),
    DOCUMENT_UUID(ValueType.TEXT, ISSUED_DOCUMENTS),
    DOCUMENT_NUMBER(ValueType.TEXT, ISSUED_DOCUMENTS),
    ISSUED_AT(ValueType.TEXT, ISSUED_DOCUMENTS),
    DOCUMENT_TYPE(ValueType.CODE, ISSUED_DOCUMENTS),
    TOTAL_AMOUNT(ValueType.AMOUNT, ISSUED_DOCUMENTS),
    PLATFORM(ValueType.CODE, AD_SPEND),
    CAMPAIGN(ValueType.TEXT, AD_SPEND),
    CHANNEL(ValueType.CODE, AD_SPEND),
    TRANSACTION_REF(ValueType.TEXT, WALLET, PAYOUT),
    PARENT_TRANSACTION_REF(ValueType.TEXT, PAYOUT),
    CASE_REF(ValueType.TEXT, PAYOUT),
    FEE_TYPE(ValueType.CODE, WALLET, MARKETPLACE),
    FEE_AMOUNT(ValueType.AMOUNT, PAYOUT, MARKETPLACE),
    FEE_VAT(ValueType.AMOUNT, PAYOUT, MARKETPLACE),
    PAYOUT_REF(ValueType.TEXT, WALLET),
    ORDER_LINE_NO(ValueType.INTEGER, MARKETPLACE);

    private final ValueType type;
    private final Set<StatementKind> kinds;

    CanonicalField(ValueType type, StatementKind first, StatementKind... more) {
        this.type = type;
        this.kinds = EnumSet.of(first, more);
    }

    public ValueType type() {
        return type;
    }

    /** The statement kinds whose templates may bind this field. */
    public Set<StatementKind> kinds() {
        return kinds;
    }

    public boolean appliesTo(StatementKind kind) {
        return kinds.contains(kind);
    }
}
