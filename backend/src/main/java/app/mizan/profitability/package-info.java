/**
 * Profitability (R2c; docs/spec/r2c.md): contribution margin per order line and component (schema {@code profit}).
 *
 * <p>Public API: the job payload {@link app.mizan.profitability.RebuildMargins}. SQL contract:
 * {@code profit.v_order_margin}.
 */
// docs/spec/r2c.md (Modulith-verified).
@ApplicationModule(allowedDependencies = {"platform :: *", "ledger", "commerce", "intake"})
package app.mizan.profitability;

import org.springframework.modulith.ApplicationModule;
