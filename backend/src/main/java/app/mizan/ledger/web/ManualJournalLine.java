package app.mizan.ledger.web;

import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record ManualJournalLine(
        UUID accountId,
        String side,
        long amountMinor,
        String description,
        String taxCode,
        String taxRole,
        String taxKey) {
}
