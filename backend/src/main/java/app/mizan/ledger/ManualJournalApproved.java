package app.mizan.ledger;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code ManualJournalApproved} (r2b 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record ManualJournalApproved(
        UUID approvalRequestId,
        LocalDate documentDate,
        String description,
        String currency,
        List<Line> lines,
        UUID makerId,
        UUID approverId) {

    /** One line. */
    public record Line(
            String accountCode,
            String side,
            long amountMinor,
            String description,
            String taxCode,
            String taxRole,
            String taxKey) {
    }
}
