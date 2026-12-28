/**
 * Ledger module, public API (SPEC 1.1, 4.1-4.4, 5.2; design in {@code docs/spec/ledger.md}).
 *
 * <p>Other modules use the ledger in exactly these ways:
 * <ul>
 *     <li>{@link app.mizan.ledger.BusinessEvents#submit} inside their own transaction (the one cross-module command
 *     bean), with the event types of {@link app.mizan.ledger.BusinessEventTypes}, open-item keys built by
 *     {@link app.mizan.ledger.OpenItemKeys} and account names from {@link app.mizan.ledger.SystemAccounts};</li>
 *     <li>the SQL views {@code ledger.v_account, v_fiscal_period, v_journal, v_posting, v_open_item, v_business_event,
 *     v_fx_rate} and the function {@code ledger.fn_account_balances(entity, as_of)};</li>
 *     <li>the job types of {@link app.mizan.ledger.LedgerJobs};</li>
 *     <li>postingrules implements the {@link app.mizan.ledger.JournalComposer} SPI; the seed builder calls
 *     {@link app.mizan.ledger.LedgerSetup}.</li>
 * </ul>
 * Everything else ({@code internal}, {@code web}) is private to the module.
 */
// SPEC 4.1 (Modulith-verified): the only modules this one may use.
@ApplicationModule(allowedDependencies = {"platform :: *", "intake"})
package app.mizan.ledger;

import org.springframework.modulith.ApplicationModule;
