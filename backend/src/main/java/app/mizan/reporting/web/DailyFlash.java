package app.mizan.reporting.web;

import java.time.LocalDate;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /api/reports/daily-flash} (r2b 6.5 R2): the figures of {@code reportDate} (the day before
 * {@code businessDate}). {@code tiles}: {@code deliveredCod{parcels, amountMinor}, rto{parcels},
 * remittances[{providerCode, expectedMinor, receivedMinor, overdueItems}], moneyAccounts[{code, name, currency,
 * balanceMinor}], paymentsDue{status, count, amountMinor}, chequesDue{status, count, amountMinor},
 * approvalsWaiting{count, amountMinor}, claimsNearWindow{count, exposureMinor}}; amounts in minor units.
 */
public record DailyFlash(
        UUID entityId,
        LocalDate businessDate,
        LocalDate reportDate,
        JsonNode tiles,
        FlashRecipients recipients,
        String currency) {

    /** The entity setting {@code dailyFlash.recipientUserIds}: how many, and whether the caller is one. */
    public record FlashRecipients(int count, boolean includesMe) {
    }
}
