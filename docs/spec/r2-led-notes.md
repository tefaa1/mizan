# R2 LED lane: decisions and hand-offs

Lane LED (ledger, postingrules, V19_x, V24_x, web features ledger / postingrules / golive). Decisions taken while
building R2a..R2c; the specs win where they are explicit.

## Posting engine
- Realized FX (r2a 2.9): a rule marks a settling line `"functionalAmount": "CARRYING"` (key required). The ledger
  takes the item's carrying functional amount (pro rata HALF_EVEN, the whole functional balance when the line clears
  the item; the SPOT rate when the item is absent or in another currency), adds per foreign currency the
  CURRENCY_EXCHANGE_{X} leg (txn -T, functional -C) and CURRENCY_EXCHANGE_{functional} leg (C, C), and books the
  residue to REALIZED_FX. Rules never list the trading legs. A CARRYING line in the functional currency is a plain line.
  KSA has no CURRENCY_EXCHANGE_SAR account: SA01 has no foreign-currency settlements in R2.
- Tax tags: `"tax": {"role": "BASE"|"TAX", "key": "<template>"}` on a line template, written to `posting.tax_role /
  tax_key`; a tag needs a taxCode (parser error otherwise); reversals copy tags.
- `"signed": {"amount": ..., "side": DEBIT|CREDIT}` amount operator (manual journals).
- `journalKind` on a line rule: RULE (default) or ADJUSTMENT. ADJUSTMENT routes by `PeriodRouter.routeAdjustment`: the
  date's own REGULAR period unless CLOSED (then `period_closed`), so SOFT_CLOSED and REOPENED periods take it.
- REVALUATION lines (fx-revaluation, functional-only, txn 0) may sit on control accounts without a key (trigger
  re-created in V19_5_1); they are reversed on day 1 of the next period.
- `functionalCurrency` is injected into object payloads that lack it (reverse-charge VAT lines use it).
- `fn_number_journals` also sets `entity_seq` (V19_5_1); `fn_invariant_report` = R1 rows (kept as
  `fn_invariant_report_r1`) + `entity_seq_gapless` + `frozen_balances_match`.

## Rulesets
- EG-SYSTEM = `eg-system.json` + the rules of `postingrules/r2a.json` and `r2c.json` appended. KSA-SYSTEM is the same
  text with code KSA-SYSTEM / pack KSA, effective 2026-09-01, installed for KSA entities instead of EG-SYSTEM.
- Editor: custom code `{ENTITYCODE}-CUSTOM` from a SYSTEM base; the definition's `code` is overwritten by the row's.
  Simulation reads the period's POSTED events (document date in the period), composes with the draft in memory and
  compares functional amounts per account with the live journal; foreign lines without a functional amount use the
  live journal's average rate of that currency; CARRYING trading legs are not simulated. ReverseEvent compositions
  count as unchanged.
- V24_5_1 relaxes `posting_ruleset_effective_check`: a PROPOSED row carries its requested `effective_from` (the V24_5
  MZ023 guard reads it); REJECTED clears it.
- RULESET_ACTIVATION: `openForReview` (falls back to `open` while platform lacks it), permission `approvals:final`;
  on approval the previous ACTIVE version of the purpose gets `effective_to = effectiveFrom - 1` (SUPERSEDED) and
  `postingrules.repost` is enqueued per OPEN REGULAR period ending on or after effectiveFrom. The job calls
  `ledger.LedgerReposts.repostBatch` (200 per transaction): reversal (source postingrules / repost / eventId, no
  business event), event back to PENDING, worker posts generation n+1. `unchanged` is always 0 (events whose live
  journal already used the new version are not selected).

## Event payload contracts the producers must follow
- PaymentReleased (PAY): `allocations[].amountMinor` is the gross settled in the allocation's own `currency`
  (the bill currency); `amountMinor` = sum(allocations) - discounts - WHT in the payment currency.
- VatReturnLocked (TAX): `lines[].amountMinor` signed debit-positive; their sum = `netMinor`.
- BankLineCategorized (OPS): `coding.lines[]` for CODED, `cardLedgerAccountId`, `cashLedgerAccountId`;
  BankLineMatched gains `currency` and `txnAmountMinor` for foreign allocations.

## APIs added for other lanes
- `ledger.Periods` (softClose, close, checkReopenable, reopen, ensureThrough) and `ledger.LedgerNumbering.numberNow`
  for CLS; locks: close lock, numbering lock, row FOR UPDATE; If-Match versions; audit `period.*`.
- `ledger.ChartOfAccounts.install(entityId, pack)` (idempotent, `on conflict do nothing`), `ledger.FxRates.record`.
- `ledger.LedgerReposts`; `LedgerJobs.PROFITABILITY_EVENTS_POSTED` and `PROFITABILITY_EVENT_TYPES` (the posting
  worker enqueues `profitability.events-posted` with `EventsPosted(entityId, ids)` per batch and entity; the list
  lives in the ledger because the worker is the ledger's; `postingrules.ProfitabilityFeed.EVENT_TYPES` points to it).
- GET /api/journals: `originalPeriodId` filter, `originalPeriodId` / `originalPeriodCode` fields (added at the end of
  JournalSummaryDto). GET /api/open-items: `itemKey` filter (`keyPrefix` existed).
- POST /api/journals (L1): 201 ManualJournalSubmission; 422 unbalanced_journal_request, control_account_not_allowed,
  account_not_postable, invalid_tax_tag, account_not_found; 409 /problems/period-closed with periodId and periodCode.
- Go-live OPENING_ITEMS: line type PLATFORM_WALLET (or WALLET) without an explicit key gets `WALLET:{providerCode}`.
