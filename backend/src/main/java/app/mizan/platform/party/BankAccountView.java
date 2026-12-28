package app.mizan.platform.party;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** A payee bank account without the IBAN (r2a 6.3 {@code BankAccountView}). */
public record BankAccountView(UUID id, UUID partyId, String currency, String bankName, String bic, String holderName,
        String ibanLast4, String state, String origin, Instant requestedAt, UUID verifiedBy, UUID approvedBy,
        LocalDate coolingOffUntil, LocalDate activatedOn, LocalDate retiredOn, UUID replacesAccountId,
        UUID letterDocumentId, UUID approvalRequestId, int version) {
}
