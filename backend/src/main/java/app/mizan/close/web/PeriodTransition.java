package app.mizan.close.web;

import java.time.Instant;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md), typed by lane CLS (r2b 6.4).
 */
public record PeriodTransition(
        UUID periodId,
        String from,
        String to,
        String status,
        int version,
        int closeCount,
        Balances balances,
        UUID approvalRequestId) {

    /** Frozen balances written by a CLOSE ({@code recomputed} after a reopen). */
    public record Balances(boolean recomputed, int accounts, long debitMinor, long creditMinor, Instant frozenAt) {
    }
}
