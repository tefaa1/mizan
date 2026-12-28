package app.mizan.banking.internal;

import app.mizan.platform.money.BalanceGuards;
import app.mizan.banking.BankLineCategorized;
import app.mizan.banking.BankLineState;
import app.mizan.banking.BankRuleView;
import app.mizan.banking.BankingEvents;
import app.mizan.banking.MoneyAccountView;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.time.AppClock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Applies the entity's ACTIVE bank rules to UNMATCHED lines (docs/spec/banking.md 9): CATEGORIZED with the winning
 * rule, {@code BankLineCategorized} submitted (document date = value date), audited {@code bankline.categorized}.
 */
@Component
class Categorizer {

    private final JdbcClient jdbc;
    private final BankRuleService rules;
    private final BusinessEvents events;
    private final AuditLog audit;
    private final AppClock clock;
    private final LegalEntities entities;
    private final LineCoding coding;
    private final BalanceGuards balances;

    Categorizer(JdbcClient jdbc, BankRuleService rules, BusinessEvents events, AuditLog audit, AppClock clock,
            LegalEntities entities, LineCoding coding,
            BalanceGuards balances) {
        this.balances = balances;
        this.coding = coding;
        this.jdbc = jdbc;
        this.rules = rules;
        this.events = events;
        this.audit = audit;
        this.clock = clock;
        this.entities = entities;
    }

    /** Categorizes what the rules recognize among {@code lines} (UNMATCHED ones); returns the categorized lines. */
    List<BankLineRow> categorize(MoneyAccountView account, List<BankLineRow> lines) {
        List<BankRuleView> active = rules.active(account.entityId());
        List<BankLineRow> categorized = new ArrayList<>();
        if (active.isEmpty() || lines.isEmpty()) {
            return categorized;
        }
        boolean financeOps = entities.find(account.entityId()).map(e -> e.mode() == EntityMode.FINANCE_OPS)
                .orElse(false);
        for (BankLineRow line : lines) {
            if (line.state() != BankLineState.UNMATCHED) {
                continue;
            }
            Optional<RuleMatcher.Match> match = RuleMatcher.match(line.toRuleLine(), active, financeOps);
            if (match.isEmpty()) {
                continue;
            }
            RuleMatcher.Match m = match.get();
            BankLineCategorized payload;
            try {
                payload = coding.payload(account, line, m.category(), m.categoryReference(), m.rule().coding());
            } catch (RuntimeException unresolved) {
                continue; // a rule whose coding no longer resolves leaves the line for a person
            }
            int updated = jdbc.sql("""
                            update banking.bank_line
                            set state = 'CATEGORIZED', category = :category, category_reference = :reference,
                                bank_rule_id = :rule, bank_rule_version = :ruleVersion, categorized_at = :now,
                                coding = cast(:coding as jsonb), version = version + 1
                            where id = :id and state = 'UNMATCHED'
                            """)
                    .param("category", m.category().name())
                    .param("reference", m.categoryReference())
                    .param("rule", m.rule().id())
                    .param("ruleVersion", m.rule().ruleVersion())
                    .param("now", Sql.ts(clock.instant()))
                    .param("coding", payload.coding() == null ? null
                            : RuleCoding.JSON.writeValueAsString(payload.coding()))
                    .param("id", line.id())
                    .update();
            if (updated == 0) {
                continue;
            }
            events.submit(new BusinessEventDraft(account.entityId(), BankingEvents.BANK_LINE_CATEGORIZED,
                    BankingEvents.bankLineCategorizedKey(line.id()), line.valueDate(), BankingEvents.SOURCE_MODULE,
                    BankingEvents.SOURCE_BANK_LINE, line.id(), payload));
            if (payload.cashMoneyAccountId() != null) {
                String box = jdbc.sql("select code from banking.money_account where id = :id")
                        .param("id", payload.cashMoneyAccountId()).query(String.class).single();
                balances.move(account.entityId(), CashBoxBalances.key(box), Math.abs(line.amountMinor()),
                        account.currency(), "BANKLINE:" + line.id());
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("category", m.category().name());
            data.put("categoryReference", m.categoryReference());
            data.put("ruleCode", m.rule().code());
            data.put("ruleVersion", m.rule().ruleVersion());
            data.put("amountMinor", line.amountMinor());
            data.put("moneyAccountId", account.id().toString());
            audit.recordForEntity(account.entityId(), Actor.rule(), "bankline.categorized", "bank_line",
                    line.id().toString(), "Categorized line " + line.lineNo() + " as " + m.category() + " by rule "
                            + m.rule().code() + " v" + m.rule().ruleVersion(), data);
            categorized.add(line);
        }
        return categorized;
    }
}
