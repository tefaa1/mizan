package app.mizan.banking;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Create or update of a money account with the R2a columns (r2a 2.7, 6.6 K1). On create every field except the optional
 * ones is required; on update a null field keeps its value. {@code state} CLOSED closes the account.
 *
 * @param openingBalanceMinor for a CASH_BOX this also seeds {@code cash_balance_minor}
 */
public record MoneyAccountSetup(
        UUID entityId,
        String code,
        MoneyAccountKind kind,
        String name,
        UUID bankPartyId,
        String bankName,
        String currency,
        String accountRef,
        UUID ledgerAccountId,
        Long openingBalanceMinor,
        LocalDate openingDate,
        String iban,
        String bic,
        String fileFormat,
        Long paymentFloorMinor,
        Long firstChequeNumber,
        UUID custodianUserId,
        UUID settledByMoneyAccountId,
        MoneyAccountState state) {
}
