package app.mizan.platform.payees;

import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record BankAccountCommand(
        String op,
        UUID accountId,
        String currency,
        String bankName,
        String bic,
        String accountHolderName,
        String iban,
        String reason) {
}
