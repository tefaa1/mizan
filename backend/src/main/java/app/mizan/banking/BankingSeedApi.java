package app.mizan.banking;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Seed hook of the banking module (docs/spec/banking.md, "Seed hooks"): installs the R1 money accounts and bank rules
 * through {@link MoneyAccounts} and {@link BankRules}, so the seed builder never writes banking tables itself.
 *
 * <p>Call it with the tenant bound and the legal entity in the entity scope, after the ledger chart (accounts 1110 and
 * 1120) and the BANK parties PCB and DTB exist.
 */
public interface BankingSeedApi {

    /** The R1 accounts: code, bank party code, ledger account code, name. */
    List<SeedAccount> SEED_ACCOUNTS = List.of(
            new SeedAccount("PCB-EGP", "PCB", "1110", "PCB current account (EGP)"),
            new SeedAccount("DTB-EGP", "DTB", "1120", "DTB current account (EGP)"));

    /** One seed account. */
    record SeedAccount(String code, String bankPartyCode, String ledgerAccountCode, String name) {
    }

    /** What {@link #installSeed} left in place. */
    record SeedResult(List<MoneyAccountView> accounts, List<BankRuleView> rules) {
    }

    /**
     * Installs the EGP bank accounts PCB-EGP (ledger 1110) and DTB-EGP (ledger 1120), opening at {@code openingDate}
     * with the go-live bank balance of the account when an OPENING_ITEMS file already states one (else 0), and the R1
     * bank rules, activated: BANK-CHARGES (debits whose narration has 'عمولة تحويل', 'مصاريف إدارة حساب' or 'ACCOUNT
     * MAINTENANCE FEE'), WAREHOUSE-RENT (debits with 'خصم إيجار مخزن العبور', SYSTEM_OF_RECORD; only in FINANCE_OPS
     * entities) and OWN-TRANSFER (reference or narration token starting XFER-), in that priority order.
     *
     * <p>Idempotent: an account code or rule code that already exists in the entity is left as it is.
     *
     * @throws IllegalStateException when a ledger account or bank party of the seed is missing
     */
    SeedResult installSeed(UUID entityId, LocalDate openingDate);
}
