# Reports test ids (screen 20, `/app/reports`; print view `/app/reports/statement-of-account/:partyId/print`)

Tabs are links: `/app/reports` (waterfall), `?tab=aging`, `?tab=soa&partyId=&from=&to=`, `?tab=reconciliation`;
`?period=2026-11` picks the waterfall period (none = to date). Pickers are native `<select>` (Playwright `selectOption`).

| Test id | Element | Tour step |
|---|---|---|
| `reports-page` | page root | 4 |
| `reports-waterfall` | waterfall section; contains `figure[data-balanced]` and `[data-bar="exchanges"]`, `[data-bar="return-pickups"]`, `[data-bar="unexplained"]` (bar keys = API band keys) | 4 |
| `reports-waterfall-period` | period `<select>` (`""` = to date, else `2026-11`) | (optional, 4) |
| `reports-waterfall-drill-<band>` | drill-down button per band; drawer `reports-waterfall-drawer`, rows `reports-waterfall-drawer-row-<awb>` | (optional) |
| `reports-tab-<waterfall|aging|soa|reconciliation>` | tab links | (optional) |
| `reports-aging` | cash-at-courier aging section | (optional, 3) |
| `reports-aging-total` | aging total `Money` (= cockpit "Cash at couriers") | (optional, 3) |
| `reports-aging-bucket-<key>` | bucket tile (key kebab-cased: `0-7`, `31`) | (optional) |
| `reports-aging-row-<provider code>` | courier row (opens its statement of account) | (optional) |
| `reports-soa`, `reports-soa-provider`, `reports-soa-from`, `reports-soa-to`, `reports-soa-apply` | statement of account section and controls | (optional) |
| `reports-soa-opening`, `reports-soa-closing` | opening / closing balance `Money` | (optional) |
| `reports-soa-print`, `reports-soa-csv` | print-view link, CSV download button | (optional) |
| `reports-soa-line-<n>` | statement line rows | (optional) |
| `reports-soa-print-closing`, `reports-soa-print-meta` | print view; root carries the kit's `data-print-lang` | (optional) |
| `reports-recon`, `reports-recon-row-<source>-<strategy|all>`, `reports-recon-queue`, `reports-recon-leftovers` | reconciliation status | (optional) |

Status chips carry `data-state` (API code); amounts carry `data-minor` / `data-currency`.

## R2 additions (lane REP)

| Test id | Element | Tour step |
|---|---|---|
| `report-daily-flash`, `report-financial-statements`, `report-scorecards` | report cards on `/app/reports` (`reports:read`) | (optional) |
| `report-ap-aging`, `report-advances-and-cash`, `report-withholding` | payables report cards (`payables:read`), pages `/app/reports/<report>` (`report-page-<report>`) | R2a |
| `reports-daily-flash` | daily flash page root (`/app/reports/daily-flash`); tiles `flash-tile-<tile>` | R2b |
| `flash-recipients` | recipients note (`data-count`, `data-includes-me`), links admins to settings | R2b |

