package app.mizan.banking;

import java.util.UUID;

/**
 * The R2a columns of a money account ({@code banking.v_money_account}, r2a 2.7) next to R1's {@link MoneyAccountView}.
 *
 * @param cashBalanceMinor the cash on hand of a CASH_BOX (null for other kinds)
 */
public record MoneyAccountDetails(
        MoneyAccountView account,
        String iban,
        String bic,
        String fileFormat,
        long paymentFloorMinor,
        Long firstChequeNumber,
        UUID custodianUserId,
        UUID settledByMoneyAccountId,
        Long cashBalanceMinor) {
}
