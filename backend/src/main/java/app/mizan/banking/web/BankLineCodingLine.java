package app.mizan.banking.web;

import java.util.UUID;

/**
 * One coding line of {@code POST /api/bank-lines/{id}/coding} (r2a 6.6 K2). {@code vatTreatment}: RECOVERABLE,
 * PENDING_EVIDENCE, NON_RECOVERABLE or NONE (default NONE when {@code vatMinor} is 0, else RECOVERABLE).
 */
public record BankLineCodingLine(
        UUID accountId,
        long netMinor,
        String taxCode,
        long vatMinor,
        String costCenter,
        String description,
        String vatTreatment) {
}
