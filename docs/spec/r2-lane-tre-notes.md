# Lane TRE (treasury) build notes, R2c

Scope built: `backend/src/main/java/app/mizan/treasury/**`, `backend/src/test/java/app/mizan/treasury/**`,
`backend/src/main/resources/treasury/**` (due rules), `V141__treasury_engine.sql`, `web/src/features/treasury/**`.

## Decisions (r2c gaps, recorded here instead of asking)

- TRE-1 `V141` re-creates V140's `fn_forecast_run_validate` and `v_forecast_run` so they read the r2c 3.6 JSON
  (`weeks[].start/end`, `outflows.totalMinor`, `inputs.overdue.amountMinor`); V140 read `startDate/endDate`,
  `outflowsMinor`, `overdueMinor`. Column lists unchanged. `v_lag_sample` now resolves the provider (party, else
  `commerce.v_shipment.open_item_key`, else the code inside `REMIT:`/`PAYOUT:` keys).
- TRE-2 Lag fallback when a provider has fewer than 30 history samples: DELIVERY_TO_STATEMENT = uniform
  `[expectedLagBd, expectedLagBd + graceBd]` (`carrierHandOverLagBd` instead of `expectedLagBd` for wallets);
  STATEMENT_TO_BANK = `[1, 1 + graceBd]`; PAYOUT_TO_BANK = 1. Without a contract: 3..5 / 1..2 / 1 (source DEFAULT).
- TRE-3 Simulation order is item-major (items in key order, 2,000 draws each, one `SplittableRandom(seed)`): same
  seed, same numbers; base and varied scenario runs consume identical draws. Payout minimums of wallets and the
  per-cycle wallet totals are not simulated (cash date = next contract payout day + bank lag); RESERVE release = holding
  item's open date + `holdWeeks` (default 4).
- TRE-4 Payroll fallback: until PAY publishes payroll rows in `payables.v_cash_expectation`, treasury estimates open
  `PAYROLL:`/`SI:`/`SALTAX:` credit items (key `PAYROLL:{entityCode}:{yyyy-mm}` for net pay, the item key otherwise),
  due on `settings.payables.payrollPayDay` (default 3) / `payrollTaxDueDay` (default 15) of the next month, next
  business day. Any published row whose `expectation_key` or `reference` matches wins. Same rule as the VAT estimate.
- TRE-5 VAT estimate due rules live in `classpath:/treasury/due-rules/{eg,ksa}.json` (EG monthly, KSA quarterly, last
  day of the month after the period, previous business day; marked `verify`). Its `reference` is `TAX:{periodCode}`.
- TRE-6 `ForecastRuns.queueSnapshot/queueBacktest` are idempotent: a second call for the same entity, kind and date
  returns the existing run and enqueues nothing (instead of 409 `forecast_snapshot_exists`, which stays the database
  answer for a direct duplicate insert).
- TRE-7 A run that fails while computing goes FAILED in its own transaction (`failure` = `forecast_failed`, or
  `forecast_snapshot_invalid:{rule}` when the Java twin of the MZ031 rules refuses the weeks) and is not retried.
- TRE-8 DTOs keep the contracts-phase members (`CashPosition.totalMinor/inTransit/expectations`, `Forecast` flat
  members) and add the r2c 6.2 members (`entityId`, `entityCode`, `totalBookMinor`, `group`; `run`, `runs`, typed
  `weeks/items/accuracy/scenario`). `asOf` and `scenario` query parameters of E2 are reserved (ignored); E1 `asOf`
  dates the account rows only. Nested schemas are named `CashPosition*` / `Forecast*`.
- TRE-9 Accuracy JSON adds `weeksScored` (read by `v_forecast_run.weeks_scored`) and per week `runWeekStart`, `p10Minor`,
  `p90Minor`.
- TRE-10 Web types: `features/treasury/api-types.ts` mirrors the backend records by hand until the integrator
  regenerates `src/api/openapi.json`/`schema.d.ts` (lane folders must not edit the shared generated files).

## Needs from others

- REP: mount `GroupCashTile` (export of `@/features/treasury/GroupCashTile`) on the cockpit for sessions holding
  `treasury:read` (one line, r2c 8.5).
- Integrator: regenerate `openapi.json`/`schema.d.ts` after merge.
- SEED: call `ForecastRuns.queueBacktest(entityId, sunday)` for the Sundays of r2c 9.3 step 7 and
  `queueSnapshot(entityId, 2026-12-02)`, then run the jobs (and `treasury.evaluate-accuracy`).
- PAY: payroll rows of `payables.v_cash_expectation` (treasury's estimate covers the gap meanwhile).
