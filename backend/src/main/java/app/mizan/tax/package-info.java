/**
 * Tax module, public API (R1 part; SPEC 5.2; design in {@code docs/spec/ledger.md} section 10): effective-dated tax
 * codes per country pack, each with its legal source and last-verified date. Other modules read them through the view
 * {@code tax.v_tax_code}; the seed builder installs a country pack with {@link app.mizan.tax.TaxSetup}.
 */
// SPEC 4.1 (Modulith-verified): the only modules this one may use.
@ApplicationModule(allowedDependencies = {"platform :: *", "ledger"})
package app.mizan.tax;

import org.springframework.modulith.ApplicationModule;
