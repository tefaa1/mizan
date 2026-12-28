# Treasury test ids (screen 37 and the cockpit tile, docs/spec/r2c.md 8.2)

Amounts are `Money` (`data-minor` exact minor units, `data-currency`). Forecast figures come from `GET /api/treasury/forecast`;
the scenario rows from the same endpoint with `delayProviderPartyId` and `delayBusinessDays`.

| Test id | Element | Tour step (r2c 10) |
|---|---|---|
| `treasury-tab-position`, `treasury-tab-forecast`, `treasury-tab-accuracy` | screen tabs | |
| `treasury-currency` | the entity currency in the page header | |
| `treasury-cash-table`, `treasury-cash-row-{code}`, `treasury-cash-total` | `/app/treasury` money accounts and total book balance | |
| `treasury-group-tile` | `GroupCashTile` (exported, mounted on the cockpit by REP) | 7 |
| `treasury-group-entity-{code}`, `treasury-group-rate-source-{code}`, `treasury-group-total` | group panel rows (rate, "FX_MOCK, 2 Dec 2026"), converted total | 7 (R2C-14) |
| `treasury-run-picker`, `treasury-run-as-of` | run select (`runs[]`) and the run's as-of line | 6 |
| `treasury-forecast-chart` | band chart (closing P10-P90 area, P50 line) | 6 |
| `treasury-figures` | the figures table (13 weekly columns: inflow P10/P50/P90, outflows, net P50, closing P10/P50/P90) | 6 |
| `treasury-week-{n}` | week column header (button: opens the week drawer) | 6 |
| `treasury-week-{n}-inflow-p50` | inflow P50 of week n | 6 |
| `treasury-outflow-{category}-week-{n}` | outflow of a category in week n (PAYROLL, VAT, SUPPLIER_BILL, PAYMENT_RUN, CHEQUE, WITHHOLDING, OTHER), shown negative | 6 |
| `treasury-provider-{code}-week-{n}` | inflow P50 of a provider in week n | |
| `treasury-week-drawer`, `treasury-item-{key}`, `treasury-overdue-group` | week drawer, its items, "Overdue, not forecast" (week 1 drawer) | |
| `treasury-overdue` | overdue count and amount under the chart | |
| `treasury-scenario-provider`, `treasury-scenario-days`, `treasury-scenario-compare` | scenario panel (days default 5) | 6 |
| `treasury-scenario-table`, `treasury-scenario-week-{n}-base`, `treasury-scenario-week-{n}-varied`, `treasury-scenario-week-{n}-difference` | the provider's P50 per week, base vs varied | 6 (R2C-13) |
| `treasury-accuracy-table`, `treasury-accuracy-row-{asOf}` | `/app/treasury/accuracy` runs (click: drill-down) | |
| `treasury-simulated-history` | "Simulated history" chip on rows labelled SIMULATED_HISTORY | |
| `treasury-accuracy-drill-{asOf}` | actual vs P50 by week of one run | |
