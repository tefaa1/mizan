package app.mizan.payables.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PaymentRunUpsertRequest(
        UUID moneyAccountId,
        LocalDate valueDate,
        Integer horizonBusinessDays,
        List<UUID> includeBillIds,
        List<UUID> excludeBillIds,
        List<UUID> excludePaymentIds) {
}
