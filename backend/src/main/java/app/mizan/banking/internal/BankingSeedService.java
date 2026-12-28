package app.mizan.banking.internal;

import app.mizan.banking.BankLineCategory;
import app.mizan.banking.BankRuleState;
import app.mizan.banking.BankRuleView;
import app.mizan.banking.BankingSeedApi;
import app.mizan.banking.MoneyAccountKind;
import app.mizan.banking.MoneyAccountView;
import app.mizan.banking.NewBankRule;
import app.mizan.banking.NewMoneyAccount;
import app.mizan.banking.RuleDirection;
import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.LegalEntities;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link BankingSeedApi}: the R1 accounts and rules through the module's own services. */
@Service
class BankingSeedService implements BankingSeedApi {

    /** The R1 rules (code, name, priority, direction, tokens, reference prefix, category, transfer prefix). */
    record SeedRule(String code, String name, int priority, RuleDirection direction, List<String> tokens,
            String referencePrefix, BankLineCategory category, String transferPrefix) {
    }

    static final List<SeedRule> SEED_RULES = List.of(
            new SeedRule("BANK-CHARGES", "Bank charges and account fees", 10, RuleDirection.OUT,
                    List.of("عمولة تحويل", "مصاريف إدارة حساب", "ACCOUNT MAINTENANCE FEE"), null,
                    BankLineCategory.BANK_CHARGES, null),
            new SeedRule("WAREHOUSE-RENT", "Transit warehouse rent (booked in the system of record)", 20,
                    RuleDirection.OUT, List.of("خصم إيجار مخزن العبور"), null, BankLineCategory.SYSTEM_OF_RECORD,
                    null),
            new SeedRule("OWN-TRANSFER", "Transfers between the company's own accounts", 30, RuleDirection.ANY,
                    List.of(), "XFER-", BankLineCategory.OWN_TRANSFER, "XFER-"));

    /** R2a [O1]: in a Books-mode entity the warehouse rent is coded to RENT_EXPENSE instead of SYSTEM_OF_RECORD. */
    static final SeedRule RENT_CODED = new SeedRule("WAREHOUSE-RENT", "Transit warehouse rent", 20,
            RuleDirection.OUT, List.of("خصم إيجار مخزن العبور"), null, BankLineCategory.CODED, null);

    private final JdbcClient jdbc;
    private final MoneyAccountService accounts;
    private final BankRuleService rules;
    private final StatementProcessor statements;
    private final LegalEntities entities;

    BankingSeedService(JdbcClient jdbc, MoneyAccountService accounts, BankRuleService rules,
            StatementProcessor statements, LegalEntities entities) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.rules = rules;
        this.statements = statements;
        this.entities = entities;
    }

    @Override
    @Transactional
    public SeedResult installSeed(UUID entityId, LocalDate openingDate) {
        List<MoneyAccountView> installed = new ArrayList<>();
        List<MoneyAccountView> existing = accounts.list(entityId);
        for (SeedAccount seed : SEED_ACCOUNTS) {
            Optional<MoneyAccountView> found = existing.stream().filter(a -> a.code().equals(seed.code())).findFirst();
            if (found.isPresent()) {
                installed.add(found.get());
                continue;
            }
            UUID ledgerAccount = jdbc.sql("""
                            select id from ledger.v_account where entity_id = :e and code = :code
                            """)
                    .param("e", entityId).param("code", seed.ledgerAccountCode())
                    .query(UUID.class).optional()
                    .orElseThrow(() -> new IllegalStateException("Ledger account " + seed.ledgerAccountCode()
                            + " is missing; install the chart before the banking seed"));
            UUID bank = jdbc.sql("select id from party where code = :code and kind = 'BANK'")
                    .param("code", seed.bankPartyCode())
                    .query(UUID.class).optional()
                    .orElseThrow(() -> new IllegalStateException("BANK party " + seed.bankPartyCode()
                            + " is missing"));
            String bankName = jdbc.sql("select name_en from party where id = :id").param("id", bank)
                    .query(String.class).single();
            long opening = statements.goLiveBalance(entityId, seed.code()).orElse(0L);
            installed.add(accounts.create(new NewMoneyAccount(entityId, seed.code(), MoneyAccountKind.BANK,
                    seed.name(), bank, bankName, "EGP", null, null, ledgerAccount, opening, openingDate), null));
        }
        boolean financeOps = entities.find(entityId).map(e -> e.mode() == EntityMode.FINANCE_OPS).orElse(false);
        List<BankRuleView> present = rules.list(entityId);
        List<BankRuleView> result = new ArrayList<>();
        List<SeedRule> seedRules = new ArrayList<>(SEED_RULES);
        if (!financeOps) {
            seedRules.add(RENT_CODED);
        }
        for (SeedRule seed : seedRules) {
            if (seed.category() == BankLineCategory.SYSTEM_OF_RECORD && !financeOps) {
                continue;
            }
            Optional<BankRuleView> found = present.stream().filter(r -> r.code().equals(seed.code()))
                    .filter(r -> r.state() == BankRuleState.ACTIVE).findFirst()
                    .or(() -> present.stream().filter(r -> r.code().equals(seed.code())).findFirst());
            // an entity moved to Books mode after its first install gets the coded rent as the rule's next version
            if (found.isPresent() && (financeOps || found.get().category() != BankLineCategory.SYSTEM_OF_RECORD)) {
                result.add(found.get());
                continue;
            }
            BankRuleView draft = rules.createVersion(new NewBankRule(entityId, seed.code(), seed.name(),
                    seed.priority(), null, seed.direction(), seed.tokens(), seed.referencePrefix(), null, null,
                    seed.category(), seed.transferPrefix(), seed.category() == BankLineCategory.CODED
                    ? RuleCoding.single("RENT_EXPENSE") : null), null);
            result.add(rules.activate(draft.id(), draft.version(), null));
        }
        return new SeedResult(List.copyOf(installed), List.copyOf(result));
    }
}
