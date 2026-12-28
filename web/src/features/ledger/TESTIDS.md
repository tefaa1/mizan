# Ledger: test ids (screens 17-19)

| Test id | Element | R1 tour step |
|---|---|---|
| `trial-balance-total-debit` | trial balance total debits: kit `Money` with `data-minor` / `data-currency` (`TrialBalanceDto.totalDebitMinor`) | 14 |
| `trial-balance-total-credit` | trial balance total credits (`totalCreditMinor`) | 14 |
| `trial-balance-balanced` | balance chip, `data-state` `BALANCED` / `UNBALANCED` | 14 |
| `trial-balance-as-of`, `trial-balance-as-of-input`, `trial-balance-include-zero` | the date shown, the as-of date filter (URL `?asOf=`), the zero-balance toggle (`?includeZero=true`) | - |
| `trial-balance-row-<accountCode>`, `trial-balance-debit-<accountCode>`, `trial-balance-credit-<accountCode>` | one account's row (Enter or click opens its GL detail) and its amounts | - |
| `accounts-row-<code>`, `accounts-toggle-<code>`, `accounts-control-<code>` | chart row, fold button of a parent, control-account badge | - |
| `accounts-search`, `accounts-type-filter`, `accounts-count`, `accounts-table` | chart toolbar | - |
| `journals-row-<journalId>`, `journals-number-<journalId>` | journal list row and its number | (2: the opening journal is also at `/app/journals/<id>`) |
| `journals-search`, `journals-period`, `journals-kind`, `journals-module`, `journals-from`, `journals-to`, `journals-late` | journal filters (URL `?q=&periodId=&kind=&sourceModule=&from=&to=&late=true&businessEventId=`) | - |
| `journal-kind`, `journal-numbering` (`data-state` NUMBERED / PENDING), `journal-balanced` | journal detail chips | - |
| `journal-total-debit`, `journal-total-credit`, `journal-debit-<lineNo>`, `journal-credit-<lineNo>`, `journal-line-<lineNo>`, `journal-open-item-<lineNo>` | journal lines (Money with `data-minor`) | - |
| `journal-source`, `journal-source-link`, `journal-event-journals`, `journal-ruleset`, `journal-reverses`, `journal-reversed-by` | source document, business event and rule links | - |
| `gl-opening`, `gl-closing`, `gl-balance-<postingId>`, `gl-row-<postingId>`, `gl-from`, `gl-to`, `gl-open-item-filter` | GL detail (`/app/trial-balance/<accountId>?from=&to=&openItemKey=`) | - |

## Note for the integration phase
The tour skeleton reads `trialBalance.totals.debitMinor`; the generated contract (`TrialBalanceDto`) has
`totalDebitMinor` / `totalCreditMinor` at the top level and no `totals` object.

## Decisions (web lane)
- GL detail is its own route under the trial balance (`/app/trial-balance/:accountId`), so a drill-down is a link
  that can be shared and the back button returns to the trial balance at the same date.
- The chart tree is a DataTable (one tab stop, arrow keys) with indentation and fold buttons; while a search or a
  type filter is active every match is shown with its ancestors and folding is off.
- The opening balance on GL detail is derived from the first line (`runningBalanceMinor - functionalAmountMinor`),
  because the API carries the running balance, not a separate opening figure.
- Journal source links: ORDER, STATEMENT, CLAIM, EXCEPTION, MATCH_GROUP and LEGAL_ENTITY have screens; any other
  source shows module, type and id with a link to its audit trail.

## R2b: manual journals (L1, screen 18 drawer "New journal")
| Test id | Element | Tour |
|---|---|---|
| `journals-new` | "New journal" button on `/app/journals` (sessions with `journals:create`) | r2b 6 |
| `journal-form` | the drawer | - |
| `journal-form-date`, `journal-form-description` | document date, description (5..200) | r2b 6 |
| `journal-form-line-<n>-account`, `journal-form-line-<n>-debit`, `journal-form-line-<n>-credit` | line n (1-based): postable, active, non-control accounts only; typing a debit clears the credit and back | r2b 6 |
| `journal-form-add-line`, `journal-form-balance` (`data-state` BALANCED / UNBALANCED) | add a line, balance indicator | - |
| `journal-form-submit` | submit for approval (disabled until balanced); sends `Idempotency-Key` | r2b 6 |
| `journal-form-problem` | ProblemAlert of a refused submit; for `/problems/period-closed` the detail names the period code | r2b 6 |

Decisions: the drawer sends amounts in the entity's functional currency (no currency picker; the API defaults it);
tax tags are API-only in R2b (the form has no tag fields). The web test personas lack `journals:create`, so the test
renders the drawer directly.
