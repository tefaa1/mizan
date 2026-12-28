package app.mizan.banking;

import java.time.LocalDate;
import java.util.UUID;

/** A money account as other modules and the seed builder see it ({@code banking.v_money_account}). */
public record MoneyAccountView(
        UUID id,
        UUID entityId,
        String code,
        MoneyAccountKind kind,
        String name,
        UUID bankPartyId,
        String bankName,
        String currency,
        String ibanLast4,
        String accountRef,
        UUID ledgerAccountId,
        long openingBalanceMinor,
        LocalDate openingDate,
        MoneyAccountState state,
        UUID lastStatementId,
        LocalDate lastStatementEndDate,
        Long lastClosingBalanceMinor,
        long statementGapMinor,
        int version) {
}
