/**
 * Reporting (PRODUCT 7, SPEC 5.8, design in {@code docs/spec/reporting.md}): the finance cockpit, the COD money
 * waterfall, cash-at-courier aging, statements of account, reconciliation status, the summarized-journal exports with
 * their tie-out and the journal feed.
 *
 * <p>This base package is the module's API: the REST DTOs, {@link app.mizan.reporting.ReportingApi} (read-only figures
 * for the seed builder and its story checks) and {@link app.mizan.reporting.ReportingTopics}. Reporting owns no table:
 * it reads the other modules only through their {@code v_*} views and {@code fn_*} functions and publishes
 * {@code reporting.fn_waterfall}, {@code reporting.fn_courier_flows}, {@code reporting.fn_age_bucket} and the view
 * {@code reporting.v_waterfall_check} (read by {@code ledger.fn_invariant_report()}). Sub-packages are internal.
 */
// SPEC 4.1 (Modulith-verified): reporting -> platform (+ SQL views only).
@ApplicationModule(allowedDependencies = {"platform :: *"})
package app.mizan.reporting;

import org.springframework.modulith.ApplicationModule;
