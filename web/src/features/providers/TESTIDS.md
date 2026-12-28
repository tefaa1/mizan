# Providers and contracts: test ids (screen 10, `/app/providers`)

Not used by the R1 tour (steps 1-15); listed for later tours. `q` = lower-case, non-alphanumerics to `-`.

| Test id | Element |
|---|---|
| `providers-table`, `providers-row-<q(code)>` | providers (`providers-row-swift`, `providers-row-shiphub`); Enter/click opens the contract (URL `?provider=<id>`) |
| `providers-contract` (`data-version`) | the shown contract version |
| `providers-versions`, `providers-version-<n>` | version switch (URL `?version=n`; the version in force has no parameter) |
| `providers-terms` | terms (COD fee, return/refusal fees, VAT, rounding, tolerance, lag, payout, response time) |
| `providers-rate-card-<q(feeType-service)>`, `providers-rate-<q(feeType-zone-maxGrams)>` | rate card grid and a cell (Money, `data-minor`), e.g. `providers-rate-delivery-cairo-1000` |
| `providers-claim-windows`, `providers-window-<q(type)>` | claim windows in business days |
| `providers-liability`, `providers-liability-<q(type)>` | liability rule and cap per exception type (`default` last) |
| `providers-new-version` | New version (`contracts:manage`) |
| `providers-editor`, `providers-effective-from`, `providers-reason`, `providers-edit-rate-<q(feeType-zone-maxGrams)>`, `providers-changes`, `providers-save` | the new-version drawer |

## Decisions (web lane)
- An edit is a new version: the drawer starts from the shown version's terms and sends `PUT /api/providers/{id}/contract`
  with `If-Match: "<latestVersion>"` (from the body, else the ETag); 412/422 show as a ProblemAlert in the drawer.
- Save is disabled until at least one term differs; the effective date's minimum is the demo business date.
- Editable in R1: COD fee, return and refusal fees, VAT, tolerance (amount), rounding mode, lag, response time, every
  rate-card cell, claim windows and liability rule/cap per type. Zones, services, payout and aggregator members are
  carried over unchanged.
