package app.mizan.banking.web;

import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record MoneyAccountDetail(
        UUID id,
        String code,
        String kind,
        String name,
        String bankName,
        String currency,
        String ibanLast4,
        String iban,
        String bic,
        String fileFormat,
        long paymentFloorMinor,
        Long firstChequeNumber,
        UUID custodianUserId,
        UUID settledByMoneyAccountId,
        Long cashBalanceMinor,
        UUID ledgerAccountId,
        String state,
        int version) {
}
