# Scorecards test ids (screen 32, `/app/scorecards`, print `/app/print/reports/leakage`)

`<q>` is the provider code through `testIdQualifier` (lower case, non-alphanumerics to one dash: `NILE` -> `nile`).

| Test id | Element | Tour step |
|---|---|---|
| `scorecards-tab-scorecard`, `scorecards-tab-leakage`, `scorecards-tab-balance-tieout` | tabs (`?tab=`) | R2a 9 |
| `scorecard-row-<q>` | scorecard row per provider and month; ratios shown as `k/n` | R2a 9 |
| `scorecard-rto-<q>` | the RTO ratio cell | (optional) |
| `leakage-row-<q>` | leakage row per provider and month | R2a 9 |
| `tieout-row-<q>` | balance tie-out row (`data-flagged`) | R2a 9 |
| `tieout-flagged-<q>` | "Flagged" badge when abs(difference) > tolerance | R2a 9 |
| `tieout-difference-<q>` | difference cell (`data-minor`) | (optional) |
| `tieout-awb-<q>-<awb>` | AWB difference line under its row | (optional) |
| `scorecards-print-leakage` | link to the leakage print view | R2a 9 |
| `scorecards-leakage-print` | print body (inside the kit's print root) | R2a 9 |
| `scorecards-page`, `scorecards-scorecard`, `scorecards-leakage`, `scorecards-tieout` | page and tables | (optional) |

No element carries `data-ai-control` (ADR-014).
