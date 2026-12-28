package app.mizan.payables;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Payload of {@code BillVoided} (r2a 4.2): reverses the approval event.
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record BillVoided(
        UUID billId,
        String number,
        String reversesEventKey,
        LocalDate voidedOn,
        String reason) {
}
