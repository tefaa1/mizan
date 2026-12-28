/**
 * Settlement (SPEC 5.5, PRODUCT module 5): explains each courier and aggregator remittance line by line. It keeps the
 * effective-dated provider contracts with their rate cards, matches statement lines to shipments, audits fees against
 * the contract, checks the collected COD, raises exceptions, posts {@link app.mizan.settlement.RemittanceVerified} or
 * {@link app.mizan.settlement.StatementRevised}, and measures the remittance lag of each provider.
 *
 * <p>Public API (this package, additive changes only after the contracts phase):
 * <ul>
 *   <li>{@link app.mizan.settlement.SettlementJobs}: the job type this module handles.</li>
 *   <li>{@link app.mizan.settlement.RemittanceVerified}, {@link app.mizan.settlement.StatementRevised}: payloads of
 *       the business events this module submits (SPEC 4.3).</li>
 *   <li>{@link app.mizan.settlement.ProviderContracts}: creates and reads contract versions (the seed builder and the
 *       contract endpoints use it), with {@link app.mizan.settlement.ContractTerms} (SPEC 5.5a).</li>
 *   <li>The value sets of the SQL contract: {@link app.mizan.settlement.ProviderKind},
 *       {@link app.mizan.settlement.FeeType}, {@link app.mizan.settlement.MatchMethod},
 *       {@link app.mizan.settlement.LineRole}, {@link app.mizan.settlement.SettlementLineStatus},
 *       {@link app.mizan.settlement.SettlementExceptionType}.</li>
 * </ul>
 *
 * <p>The SQL contract is the views {@code settlement.v_contract_terms}, {@code settlement.v_settlement_line} and
 * {@code settlement.v_provider_lag} (SPEC 4.4). Disputes reads contracts only through {@code v_contract_terms}, never
 * through this package (SPEC 1.1). Internal design: {@code docs/spec/settlement.md}.
 */
// SPEC 4.1 (Modulith-verified): the only modules this one may use.
@ApplicationModule(allowedDependencies = {"platform :: *", "ledger", "intake", "disputes", "tax"})
package app.mizan.settlement;

import org.springframework.modulith.ApplicationModule;
