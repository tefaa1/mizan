package app.mizan.ledger.web;

import app.mizan.ledger.AccountType;
import app.mizan.ledger.Side;
import java.util.UUID;

/** One account of the trial balance; amounts in the functional currency, {@code balanceMinor} signed (+ = debit). */
public record TrialBalanceLineDto(
        UUID accountId,
        String accountCode,
        String systemKey,
        String nameEn,
        String nameAr,
        AccountType type,
        Side normalSide,
        UUID parentId,
        long debitMinor,
        long creditMinor,
        long balanceMinor) {
}
