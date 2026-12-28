# Profitability: test ids (screen 38 `/app/profitability`, drawer `/app/profitability/orders/:orderKey`)

## Explorer (E3 `GET /api/profitability/margins`)

| Test id | Element | R2c tour step |
|---|---|---|
| `profitability-filters` | filter bar (from, to, date basis, mode, presets) | 7 |
| `profitability-from`, `profitability-to`, `profitability-date-basis` | range inputs (default: business date - 92 days .. business date) and ORDER / OUTCOME | - |
| `profitability-mode` | native select GROUP / ROLLUP / CUBE | - |
| `profitability-preset-cod-prepaid` | dims = `paymentClass` | - |
| `profitability-preset-courier-method` | dims = `provider, paymentMethod` (also the default) | 7 |
| `profitability-dims`, `profitability-dim-<dim>` | dimension chips (`aria-pressed`; up to 3, order = chip order) | - |
| `profitability-provenance-<ACTUAL\|ESTIMATED\|ALLOCATED>` | provenance checkboxes | - |
| `profitability-estimated-banner` | "Includes estimated amounts" (when `totals.estimatedMinor > 0`) | - |
| `profitability-table` | the measures table | 7 |
| `profitability-row-<keys>` | a row; `<keys>` = the key labels joined by `\|` (party code for provider/carrier, `All` on a subtotal, `(none)` for null), e.g. `profitability-row-NILE\|COD`; `data-subtotal="true"` on ROLLUP/CUBE subtotal rows | 7 |
| `profitability-row-margin` | the margin % cell inside a row (`—` when null) | 7 |
| `profitability-bars` | contribution per first-dimension value | - |

## Order drawer (E4 `GET /api/profitability/orders/{orderKey}`)

| Test id | Element | R2c tour step |
|---|---|---|
| `profitability-order-drawer` | the drawer (opened by the route; closing returns to `/app/profitability`) | 7 |
| `profitability-order-component-<COMPONENT>` | order-level row of a component (REVENUE, COGS, SHIPPING_FEE, PAYMENT_FEE, ...) | 7 |
| `profitability-order-provenance-<COMPONENT>` | StatusChip, `data-state` = ACTUAL / ESTIMATED / ALLOCATED (ESTIMATED when any line's part is estimated) | 7 |
| `profitability-order-outcome`, `profitability-order-total` | outcome and contribution | - |
| `profitability-order-line-<sku>` | per line: components, provenance and sources | - |

Tour step 7 opens `#SB9104` with `/app/profitability/orders/ORDER%3A<orderId>` (the order key is URL-encoded).
## Landed costs (`/app/profitability/landed-costs`, COM's `GET /api/products?include=costs&costSource=LANDED`)

| Test id | Element | R2c tour step |
|---|---|---|
| `profitability-landed-table` | the table (latest LANDED row per SKU and consignment) | 5 |
| `profitability-landed-row-<sku>` | a SKU row: consignment, effective from, previous cost, on hand, consignment qty, allocations, new cost | 5 |
| `profitability-landed-allocation-<sku>-<COMPONENT>`, `profitability-landed-cost-<sku>` | allocation per component (with bill numbers), new unit cost | 5 |
