package app.mizan.intake;

import java.time.LocalDate;

/**
 * One account of a go-live opening trial balance (kind OPENING_TB, PRODUCT 4.5 step 3).
 *
 * @param lineNo      position in the file
 * @param accountCode the merchant's account code as printed ({@code reference}); the ledger maps it to its chart
 * @param accountName account name as printed ({@code description})
 * @param currency    ISO 4217 code
 * @param debitMinor  debit balance (0 or more)
 * @param creditMinor credit balance (0 or more); {@code amount_minor = debitMinor - creditMinor}
 */
public record OpeningTbLine(
        int lineNo,
        String accountCode,
        String accountName,
        String currency,
        long debitMinor,
        long creditMinor) implements CanonicalLine {

    public OpeningTbLine {
        Lines.requireLineNo(lineNo);
        Lines.requireText(accountCode, "accountCode");
        Lines.requireCurrency(currency);
        Lines.requireNotNegative(debitMinor, "debitMinor");
        Lines.requireNotNegative(creditMinor, "creditMinor");
    }

    @Override
    public LineType lineType() {
        return LineType.TB;
    }

    /** Signed balance: positive = debit. */
    @Override
    public long amountMinor() {
        return Math.subtractExact(debitMinor, creditMinor);
    }

    /** A trial balance line has no date of its own (the statement's period is the opening date). */
    @Override
    public LocalDate txnDate() {
        return null;
    }

    @Override
    public String reference() {
        return accountCode;
    }

    @Override
    public String description() {
        return accountName;
    }
}
