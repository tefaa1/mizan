package app.mizan.disputes;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Job payload of {@code disputes.record-statement-recovery} (r2c 5).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record StatementRecovery(
        UUID entityId,
        String evidenceKey,
        UUID statementId,
        UUID statementLineId,
        long amountMinor,
        String currency,
        LocalDate documentDate) {
}
