# Cockpit test ids (screen 2, `/app`)

Every tile is a link (or a plain block when it leads nowhere). The first `[data-minor]` inside a tile is the tile's
amount (`Money`: `data-minor` exact minor units, `data-currency`). Tile keys are the `key` values of `GET /api/cockpit`.

| Test id | Element | Tour step |
|---|---|---|
| `cockpit-page` | page root | 3, 11, 15 |
| `cockpit-tile-cash-at-couriers` | "Cash at couriers" tile (`expectMoney` = `GET /api/reports/cash-at-courier-aging` `totalMinor`) | 3, 15 |
| `cockpit-tile-unexplained-cod-gap` | "Unexplained COD gap" tile (= the to-date waterfall's `unexplained` band) | 3 |
| `cockpit-tile-recovered-this-month` | "Recovered this month" tile | 11 |
| `cockpit-tile-cash-at-banks`, `cockpit-tile-in-transit`, `cockpit-tile-claims-expiring`, `cockpit-tile-pending-approvals` | other tiles | (not asserted) |
| `cockpit-tile-<key>-amount`, `cockpit-tile-<key>-count` | the tile's `Money` / count inside it | (optional) |
| `cockpit-tiles` | the tile list | (optional) |
| `cockpit-as-of` | "As of <business date>" | (optional) |
| `cockpit-waterfall` | to-date waterfall section; contains the kit's `figure[data-balanced]` and `[data-bar="<band key>"]` | (optional) |
| `cockpit-waterfall-drill-<band>` | "orders" drill-down button of a band (needs `commerce:read`) | (optional) |
| `cockpit-waterfall-drawer` | drill-down drawer; rows `cockpit-waterfall-drawer-row-<awb>` | (optional) |
| `treasury-group-tile` | R2c group cash tile (component `GroupCashTile` of `features/treasury`), mounted when the session holds `treasury:read`; inner ids `treasury-group-entity-<code>`, `treasury-group-rate-source-<code>`, `treasury-group-total` belong to the treasury lane | R2c 7 |

No element carries `data-ai-control` (ADR-014).
