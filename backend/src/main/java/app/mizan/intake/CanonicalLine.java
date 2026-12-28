package app.mizan.intake;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.time.LocalDate;

/**
 * One verified statement line in its canonical form: one record per statement kind (PRODUCT module 4, "canonical lines
 * as a sealed interface with one record per kind"). Parsers produce them, {@code intake.statement_line.payload} stores
 * them as JSON with a {@code "kind"} discriminator (read it back with
 * {@code jsonMapper.treeToValue(payload, CanonicalLine.class)}), and the line's columns ({@code txn_date},
 * {@code reference}, {@code awb}, {@code amount_minor}, ...) are the projections below.
 *
 * <p>Amounts are signed minor units of {@link #currency()}; text is canonical ({@code ArabicText.canonicalize}: NFKC,
 * bidi marks stripped, Arabic-Indic digits as ASCII).
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "kind")
@JsonSubTypes({
        @JsonSubTypes.Type(value = RemittanceLine.class, name = "REMITTANCE"),
        @JsonSubTypes.Type(value = BankLine.class, name = "BANK"),
        @JsonSubTypes.Type(value = CourierResponseLine.class, name = "COURIER_RESPONSE"),
        @JsonSubTypes.Type(value = OpeningTbLine.class, name = "OPENING_TB"),
        @JsonSubTypes.Type(value = OpeningItemLine.class, name = "OPENING_ITEMS"),
        @JsonSubTypes.Type(value = CardLine.class, name = "CARD"),
        @JsonSubTypes.Type(value = CashCountLine.class, name = "CASH_COUNT"),
        @JsonSubTypes.Type(value = PayrollLine.class, name = "PAYROLL"),
        @JsonSubTypes.Type(value = BalanceReportLine.class, name = "BALANCE_REPORT"),
        @JsonSubTypes.Type(value = StockSnapshotLine.class, name = "STOCK_SNAPSHOT"),
        @JsonSubTypes.Type(value = IssuedDocumentLine.class, name = "ISSUED_DOCUMENTS"),
        @JsonSubTypes.Type(value = WalletLine.class, name = "WALLET"),
        @JsonSubTypes.Type(value = PayoutLine.class, name = "PAYOUT"),
        @JsonSubTypes.Type(value = MarketplaceLine.class, name = "MARKETPLACE"),
        @JsonSubTypes.Type(value = AdSpendLine.class, name = "AD_SPEND")})
public sealed interface CanonicalLine
        permits RemittanceLine, BankLine, CourierResponseLine, OpeningTbLine, OpeningItemLine, R2Line {

    /** Position in the statement, 1.. in file order. */
    int lineNo();

    /** {@code line_type}. */
    LineType lineType();

    /** ISO 4217 code of every amount of the line. */
    String currency();

    /** {@code amount_minor}: the line's signed amount (see each record). */
    long amountMinor();

    /** {@code txn_date}: the line's business date, if it has one. */
    LocalDate txnDate();

    /** {@code value_date}: BANK only. */
    default LocalDate valueDate() {
        return null;
    }

    /** {@code reference}: order number, customer reference, ticket or account code, if any. */
    String reference();

    /** {@code awb}, if the line names a parcel. */
    default String awb() {
        return null;
    }

    /** {@code carrier_code}: the carrier an aggregator line names. */
    default String carrierCode() {
        return null;
    }

    /** {@code description}: narration, note or name, if any. */
    String description();

    /** The statement kind this record belongs to (the JSON discriminator). */
    default StatementKind statementKind() {
        return switch (this) {
            case RemittanceLine line -> StatementKind.REMITTANCE;
            case BankLine line -> StatementKind.BANK;
            case CourierResponseLine line -> StatementKind.COURIER_RESPONSE;
            case OpeningTbLine line -> StatementKind.OPENING_TB;
            case OpeningItemLine line -> StatementKind.OPENING_ITEMS;
            case R2Line line -> line.kind();
        };
    }
}
