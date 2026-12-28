package app.mizan.ledger.web;

/**
 * Totals of the go-live files in the functional {@code currency}: trial-balance debits and credits, number and signed
 * sum of the imported open items.
 */
public record GoLiveTotalsDto(
        long trialBalanceDebitMinor,
        long trialBalanceCreditMinor,
        int openItemCount,
        long openItemTotalMinor,
        String currency) {
}
