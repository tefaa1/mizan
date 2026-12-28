package app.mizan.settlement.web;

import app.mizan.platform.web.CursorPage;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code GET /api/statements/{id}/settlement}: the settlement of one statement. The header (status, footing, totals over
 * all lines) repeats on every page; {@code lines} is one keyset page ordered by line number (SPEC 2.8).
 *
 * @param status  derived from the lines; PENDING before the job ran
 * @param footing footer versus lines; {@code decision} once a finance manager decided
 * @param totals  sums over every line of the statement (not just this page)
 */
public record StatementSettlementResponse(
        UUID statementId,
        String statementKey,
        UUID providerPartyId,
        String providerCode,
        int revision,
        LocalDate statementDate,
        String currency,
        StatementSettlementStatus status,
        Footing footing,
        Totals totals,
        CursorPage<SettlementLineView> lines) {

    /**
     * Footing check: the statement's own footer (declared net) against the sum of its verified lines.
     *
     * @param declaredNetMinor null when the layout has no footer or summary (nothing to disagree with)
     * @param differenceMinor  declared minus computed; null without a footer
     * @param foots            true within the provider's tolerance or without a footer
     */
    public record Footing(
            Long declaredNetMinor,
            long computedNetMinor,
            Long differenceMinor,
            boolean foots,
            FootingDecision decision,
            UUID decidedBy,
            Instant decidedAt,
            String reason) {
    }

    /** Sums over all lines; expected sums cover the lines that have an expectation. */
    public record Totals(
            int lineCount,
            int matchedCount,
            int unmatchedCount,
            int exceptionLineCount,
            long codCollectedMinor,
            long expectedCodMinor,
            long chargedFeesMinor,
            long expectedFeesMinor,
            long chargedVatMinor,
            long expectedVatMinor,
            long netMinor,
            long varianceMinor) {
    }
}
