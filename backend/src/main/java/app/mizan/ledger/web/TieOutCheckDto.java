package app.mizan.ledger.web;

import java.util.UUID;

/**
 * One tie-out result. {@code expectedMinor} is the trial-balance (or statement) figure, {@code actualMinor} the figure
 * checked against it, {@code differenceMinor = actualMinor - expectedMinor}, all signed (+ = debit) in
 * {@code currency}. {@code blocking} checks must pass before the go-live can be submitted.
 */
public record TieOutCheckDto(
        String checkId,
        TieOutKind kind,
        boolean blocking,
        boolean passed,
        UUID accountId,
        String accountCode,
        String moneyAccountCode,
        long expectedMinor,
        long actualMinor,
        long differenceMinor,
        String currency,
        String message) {
}
