package app.mizan.banking;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * A money account to create (seed builder in R1; the money-accounts screen in R2).
 *
 * @param code                unique per entity, {@code ^[A-Z0-9][A-Z0-9_-]{0,31}$}, e.g. {@code PCB-EGP}
 * @param bankPartyId         the bank (party kind BANK); required for kind BANK
 * @param accountRef          the account identifier printed on its statements (MT940 :25:, XLSX account number), or null
 * @param ledgerAccountId     its ledger account (ledger.v_account, system key BANK, postable)
 * @param openingBalanceMinor the go-live bank balance at {@code openingDate} (the opening period end)
 */
public record NewMoneyAccount(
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
        LocalDate openingDate) {

    public NewMoneyAccount {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(ledgerAccountId, "ledgerAccountId");
        Objects.requireNonNull(openingDate, "openingDate");
        if (kind == MoneyAccountKind.BANK && bankPartyId == null) {
            throw new IllegalArgumentException("A BANK account needs its bank party");
        }
    }
}
