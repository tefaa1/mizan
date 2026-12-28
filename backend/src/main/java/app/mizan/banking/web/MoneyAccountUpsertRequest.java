package app.mizan.banking.web;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record MoneyAccountUpsertRequest(
        String code,
        String kind,
        String name,
        UUID bankPartyId,
        String bankName,
        String currency,
        String iban,
        String bic,
        String fileFormat,
        Long paymentFloorMinor,
        Long firstChequeNumber,
        UUID custodianUserId,
        UUID settledByMoneyAccountId,
        Long openingBalanceMinor,
        LocalDate openingDate,
        String state,
        UUID ledgerAccountId,
        String accountRef) {
}
