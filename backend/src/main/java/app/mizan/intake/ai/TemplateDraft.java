package app.mizan.intake.ai;

import app.mizan.intake.internal.template.DateFormat;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.DecimalSeparator;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.DigitSet;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.SignConvention;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.ThousandsSeparator;
import java.util.List;

/**
 * What the model may answer (r3.md 4.3): a closed record without nulls and without free text. Its vocabulary is the
 * R1 DSL's own (the enums are the DSL's, {@link TargetField} and {@link TotalField} name DSL fields). Integers are
 * structural row numbers; every text is a verbatim quote or a cell reference that Java checks. An answer with no
 * columns means "no proposal".
 *
 * @param sheetName         the data sheet, verbatim (empty for CSV)
 * @param headerFirstRow    first header row, 1-based
 * @param headerLastRow     last header row (at most one more)
 * @param dataStartRow      first data row
 * @param skipRowsWithLabel verbatim labels of rows inside the data sheet that are not lines
 */
public record TemplateDraft(
        String sheetName,
        int headerFirstRow,
        int headerLastRow,
        int dataStartRow,
        List<ColumnBinding> columns,
        DateFormat dateFormat,
        DigitSet digitSet,
        DecimalSeparator decimalSeparator,
        ThousandsSeparator thousandsSeparator,
        SignConvention signConvention,
        List<String> skipRowsWithLabel,
        TotalsLocator totals,
        ConstantSource statementRef,
        ConstantSource periodStart,
        ConstantSource periodEnd) {

    /**
     * @param headerPath  1 or 2 verbatim header texts, outer first (empty only for IGNORE)
     * @param sampleCell  A1 reference of one data cell of the column
     * @param sampleQuote the verbatim content of that cell
     */
    public record ColumnBinding(TargetField field, List<String> headerPath, String sampleCell, String sampleQuote) {
    }

    /** @param sheetName the sheet of the total cells, verbatim; empty = the data sheet */
    public record TotalsLocator(TotalsKind kind, String sheetName, List<TotalCell> cells) {
    }

    /** @param labelQuote the verbatim label in the same row (or right above) that names the total */
    public record TotalCell(TotalField field, String cell, String labelQuote) {
    }

    /** @param sheetName the sheet of the cell, verbatim; empty = the data sheet */
    public record ConstantSource(ConstantKind kind, String sheetName, String cell, String quote) {
    }

    /** {@code CanonicalField} names (one to one, {@code TemplateDslVocabularyTest}) and IGNORE. */
    public enum TargetField {
        AWB, ORDER_NUMBER, CARRIER_CODE, EVENT_DATE, STATUS, RETURN_REASON, WEIGHT, ZONE, COD_AMOUNT, DELIVERY_FEE,
        COD_FEE, RETURN_FEE, REFUSAL_FEE, WEIGHT_SURCHARGE, OTHER_FEE, VAT, NET_AMOUNT, BOOKING_DATE, VALUE_DATE,
        DESCRIPTION, REFERENCE, DEBIT, CREDIT, AMOUNT, BALANCE_AFTER, IGNORE
    }

    /** {@code DeclaredTotal} names, and the two bank balances ({@code StatementField}). */
    public enum TotalField {
        LINE_COUNT, COD_TOTAL, FEES_TOTAL, DELIVERY_FEE_TOTAL, COD_FEE_TOTAL, RETURN_FEE_TOTAL, REFUSAL_FEE_TOTAL,
        WEIGHT_SURCHARGE_TOTAL, OTHER_FEE_TOTAL, VAT_TOTAL, NET_TOTAL, DEBIT_TOTAL, CREDIT_TOTAL, OPENING_BALANCE,
        CLOSING_BALANCE
    }

    /** Where the declared totals are: a row under the lines, separate cells (another sheet or a block), or nowhere. */
    public enum TotalsKind {
        FOOTER_ROW, SUMMARY_SHEET, NONE
    }

    public enum ConstantKind {
        CELL, FILE_NAME, NONE
    }

    /** "I have no proposal": the offline baseline's answer. */
    public static TemplateDraft none() {
        ConstantSource nowhere = new ConstantSource(ConstantKind.NONE, "", "", "");
        return new TemplateDraft("", 1, 1, 2, List.of(), DateFormat.YMD, DigitSet.AUTO, DecimalSeparator.DOT,
                ThousandsSeparator.COMMA, SignConvention.SIGNED, List.of(),
                new TotalsLocator(TotalsKind.NONE, "", List.of()), nowhere, nowhere, nowhere);
    }

    public boolean isNone() {
        return columns.isEmpty();
    }
}
