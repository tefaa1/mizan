package app.mizan.close;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code RecurringJournalPosted} (r2b 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record RecurringJournalPosted(
        UUID recurringJournalId,
        String code,
        int revision,
        String kind,
        String periodCode,
        LocalDate occurrenceDate,
        String currency,
        List<Line> lines,
        boolean autoReverse,
        LocalDate reverseOn) {

    /** One line. */
    public record Line(
            String accountCode,
            String side,
            long amountMinor,
            String description) {
    }
}
