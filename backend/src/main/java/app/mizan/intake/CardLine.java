package app.mizan.intake;

import java.time.LocalDate;

/** A company card statement line (r2a 2.8); {@code amountMinor} signed (charges negative), statement currency. */
public record CardLine(int lineNo, LocalDate txnDate, LocalDate postingDate, String merchant, String reference,
        String currency, long amountMinor, Long originalAmountMinor, String originalCurrency) implements R2Line {

    public CardLine {
        Lines.requireLineNo(lineNo);
        Lines.requireCurrency(currency);
        if (txnDate == null && postingDate == null) {
            throw new IllegalArgumentException("A card line has a transaction or a posting date");
        }
        if (amountMinor == 0) {
            throw new IllegalArgumentException("A card line of 0");
        }
        if ((originalAmountMinor == null) != (originalCurrency == null)) {
            throw new IllegalArgumentException("originalAmountMinor and originalCurrency go together");
        }
    }

    @Override
    public LineType lineType() {
        return amountMinor < 0 ? LineType.DEBIT : LineType.CREDIT;
    }

    @Override
    public LocalDate valueDate() {
        return postingDate != null ? postingDate : txnDate;
    }

    @Override
    public String description() {
        return merchant;
    }

    @Override
    public StatementKind kind() {
        return StatementKind.CARD;
    }

    @Override
    public String baseKey() {
        return "CARD:" + (txnDate != null ? txnDate : postingDate) + ":" + amountMinor + ":"
                + (reference == null ? "" : reference);
    }
}
