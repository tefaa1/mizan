package app.mizan.banking;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Money accounts (banking module API, for the seed builder and other modules' Java code). Joins the caller's
 * transaction; the entity must be in the bound scope.
 */
public interface MoneyAccounts {

    /**
     * Creates an ACTIVE account and audits {@code moneyaccount.created}.
     *
     * @param actorUserId the user creating it (holder of {@code moneyaccounts:manage}); null = the platform (seed)
     * @throws app.mizan.platform.web.DomainException 409 {@code money_account_code_taken}, 422
     *         {@code ledger_account_not_bank} when the ledger account is not a postable BANK account
     */
    MoneyAccountView create(NewMoneyAccount account, UUID actorUserId);

    Optional<MoneyAccountView> find(UUID moneyAccountId);

    /** The entity's accounts, by code. */
    List<MoneyAccountView> list(UUID entityId);

    /**
     * R2a (K1): creates ({@code expectedVersion} null) or updates a money account with the R2a columns; audited
     * {@code moneyaccount.created} / {@code moneyaccount.updated}. A CASH_BOX starts with its opening balance as cash.
     */
    MoneyAccountDetails upsert(UUID moneyAccountId, MoneyAccountSetup setup, Integer expectedVersion,
            UUID actorUserId);

    /** R2a: the account with its R2a columns. */
    Optional<MoneyAccountDetails> details(UUID moneyAccountId);
}
