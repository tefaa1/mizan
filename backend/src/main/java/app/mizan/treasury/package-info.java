/**
 * Treasury (R2c; docs/spec/r2c.md): the cash position and the 13-week cash forecast with its backtests. Reads other
 * modules only through their SQL views (payables and tax cash expectations, banking, ledger, settlement schedules).
 *
 * <p>Public API: the job payloads {@link app.mizan.treasury.RunForecast} and {@link app.mizan.treasury.EvaluateAccuracy}.
 * SQL contract: {@code treasury.v_forecast_run}, {@code treasury.v_lag_sample}, {@code treasury.fn_forecast_weeks}.
 */
// docs/spec/r2c.md (Modulith-verified).
@ApplicationModule(allowedDependencies = {"platform :: *"})
package app.mizan.treasury;

import org.springframework.modulith.ApplicationModule;
