package app.mizan.intake;

import java.time.LocalDate;

/**
 * A line of a bank statement (kind BANK), from an XLSX template or the built-in MT940 parser.
 *
 * @param lineNo            position in the statement
 * @param bookingDate       booking (entry) date ({@code txn_date})
 * @param valueDate         value date (MT940 {@code :61:} value date; the booking date when the layout has one date)
 * @param currency          ISO 4217 code of the account
 * @param amountMinor       signed amount: positive = credit (money in), negative = debit (money out)
 * @param narration         narration as printed (canonical; Arabic narrations kept, MT940 {@code :86:})
 * @param customerReference customer reference (MT940 reference for the account owner, e.g. a statement ref), if any
 * @param bankReference     the bank's own reference (MT940 after {@code //}), if any
 * @param transactionCode   transaction type code (MT940 {@code NTRF}, {@code NCHG}), if any
 * @param balanceAfterMinor running balance after the line, if printed (tier 3 identity:
 *                          previous balance + amount = balance after)
 */
public record BankLine(
        int lineNo,
        LocalDate bookingDate,
        LocalDate valueDate,
        String currency,
        long amountMinor,
        String narration,
        String customerReference,
        String bankReference,
        String transactionCode,
        Long balanceAfterMinor) implements CanonicalLine {

    public BankLine {
        Lines.requireLineNo(lineNo);
        Lines.requireCurrency(currency);
        if (bookingDate == null && valueDate == null) {
            throw new IllegalArgumentException("A bank line has a booking date or a value date");
        }
    }

    /** CREDIT for money in (and zero), DEBIT for money out. */
    @Override
    public LineType lineType() {
        return amountMinor < 0 ? LineType.DEBIT : LineType.CREDIT;
    }

    @Override
    public LocalDate txnDate() {
        return bookingDate != null ? bookingDate : valueDate;
    }

    @Override
    public String reference() {
        return customerReference;
    }

    @Override
    public String description() {
        return narration;
    }
}
