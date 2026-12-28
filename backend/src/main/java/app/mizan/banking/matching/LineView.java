package app.mizan.banking.matching;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * A bank line as the matching engine sees it (a snapshot of {@code banking.bank_line}).
 *
 * @param amountMinor         signed: + = money in, - = money out (never zero)
 * @param narration           canonical narration as printed
 * @param narrationNormalized {@code ArabicText.normalizeForMatch(narration)}
 * @param reference           customer reference, or null
 * @param referenceNormalized {@code ArabicText.normalizeForMatch(reference)}, or null
 */
public record LineView(
        UUID id,
        UUID statementId,
        int lineNo,
        LocalDate bookingDate,
        LocalDate valueDate,
        long amountMinor,
        String currency,
        String narration,
        String narrationNormalized,
        String reference,
        String referenceNormalized) {

    public LineView {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(valueDate, "valueDate");
        Objects.requireNonNull(currency, "currency");
        if (amountMinor == 0) {
            throw new IllegalArgumentException("A bank line is never zero");
        }
        narration = narration == null ? "" : narration;
        narrationNormalized = narrationNormalized == null ? "" : narrationNormalized;
        bookingDate = bookingDate == null ? valueDate : bookingDate;
    }

    /** +1 for money in, -1 for money out. */
    public int sign() {
        return Long.signum(amountMinor);
    }
}
