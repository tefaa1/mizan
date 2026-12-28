package app.mizan.close;

import java.time.LocalDate;

/**
 * Payload of {@code RecurringJournalReversed}, {@code FxRevaluationReversed} (r2b 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record EventReversal(
        String reversesEventKey,
        LocalDate reverseOn) {
}
