package app.mizan.settlement;

import java.time.LocalDate;

/**
 * Payload of {@code ExpectedFeesAccrualReversed} (r2b 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record ExpectedFeesAccrualReversed(
        String reversesEventKey,
        LocalDate reverseOn) {
}
