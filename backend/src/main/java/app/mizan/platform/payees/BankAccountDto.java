package app.mizan.platform.payees;

import app.mizan.platform.party.BankAccountView;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** r2a 6.3 {@code BankAccountView} over the wire: never the IBAN, only its last four characters. */
public record BankAccountDto(
        UUID id,
        UUID partyId,
        String currency,
        String bankName,
        String bic,
        String ibanLast4,
        String state,
        String origin,
        LocalDate coolingOffUntil,
        LocalDate activatedOn,
        LocalDate retiredOn,
        UUID replacesAccountId,
        UUID approvalRequestId,
        int version,
        String holderName,
        Instant requestedAt,
        UUID verifiedBy,
        UUID approvedBy,
        UUID letterDocumentId) {

    public static BankAccountDto of(BankAccountView v) {
        return new BankAccountDto(v.id(), v.partyId(), v.currency(), v.bankName(), v.bic(), v.ibanLast4(), v.state(),
                v.origin(), v.coolingOffUntil(), v.activatedOn(), v.retiredOn(), v.replacesAccountId(),
                v.approvalRequestId(), v.version(), v.holderName(), v.requestedAt(), v.verifiedBy(), v.approvedBy(),
                v.letterDocumentId());
    }
}
