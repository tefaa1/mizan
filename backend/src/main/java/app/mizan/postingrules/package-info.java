/**
 * Posting rules module, public API (SPEC 5.2; design in {@code docs/spec/ledger.md} section 9): versioned,
 * effective-dated rulesets per entity that turn business events into journals. The module implements the ledger's
 * {@code JournalComposer} SPI (ledger -> postingrules never happens; postingrules depends on the ledger API and on tax
 * codes through {@code tax.v_tax_code}). Other modules read rulesets through the view {@code posting.v_posting_ruleset};
 * the seed builder installs the system rulesets with {@link app.mizan.postingrules.PostingRulesets}.
 */
// SPEC 4.1 (Modulith-verified): the only modules this one may use.
@ApplicationModule(allowedDependencies = {"platform :: *", "ledger", "tax"})
package app.mizan.postingrules;

import org.springframework.modulith.ApplicationModule;
