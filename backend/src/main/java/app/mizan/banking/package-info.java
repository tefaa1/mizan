/**
 * Banking, cash and reconciliation (PRODUCT module 6, SPEC 5.6, design in {@code docs/spec/banking.md}).
 *
 * <p>This base package is the module's API: the state enums, the job types and payloads it handles
 * ({@link app.mizan.banking.BankingJobs}, {@link app.mizan.banking.AutoMatchJob}), the business events it submits
 * ({@link app.mizan.banking.BankingEvents} with {@link app.mizan.banking.BankLineMatched},
 * {@link app.mizan.banking.BankMatchReversed}, {@link app.mizan.banking.BankLineCategorized}), the SSE topic
 * {@link app.mizan.banking.MatchingTopic} and the Java interfaces the seed builder drives
 * ({@link app.mizan.banking.MoneyAccounts}, {@link app.mizan.banking.BankRules}, {@link app.mizan.banking.Matching}).
 * Other modules read banking data through the views {@code banking.v_money_account}, {@code v_bank_line},
 * {@code v_match_group}, {@code v_match_item} and {@code v_money_account_position}. Sub-packages are internal.
 */
// SPEC 4.1 (Modulith-verified): the only modules this one may use.
@ApplicationModule(allowedDependencies = {"platform :: *", "ledger", "intake", "disputes", "ai"})
package app.mizan.banking;

import org.springframework.modulith.ApplicationModule;
