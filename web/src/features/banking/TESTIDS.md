# Banking: test ids (screens 11 `/app/workbench`, 12 `/app/money-accounts`, 13 `/app/reconciliation`)

## Matching workbench (screen 11)

| Test id | Element | R1 tour step |
|---|---|---|
| `workbench-line-<bankLineId>` | a bank line (button) in the left list; click/Enter selects it; carries `data-connector-key="line:<id>"`; holds `workbench-line-state-<bankLineId>` (StatusChip, `data-state` = line state) and `Money` (`data-minor`) | 8, 9 |
| `workbench-ambiguous-<matchGroupId>` | "Ambiguous" chip on the line of an ambiguous PROPOSED group (visible without selecting) | 8 |
| `connector-svg` + `g[data-connection]` (kit) | one connector per allocation of the selected line's group (subset-sum credit: 3) | 8 |
| `workbench-allocation-<q(openItemKey)>` | an open item allocated by the shown group (right list) | 8 |
| `workbench-candidate-<q(openItemKey)>` | a candidate open item of an UNMATCHED line (right list, `role=checkbox`, `aria-checked`); `q` = lower-case, non-alphanumerics to `-` (`REMIT:NILE:NE-20261101` -> `remit-nile-ne-20261101`) | 9 |
| `workbench-propose` | Propose match (`POST /api/match-groups`); enabled once a candidate is picked | 9 |
| `workbench-difference`, `workbench-allocated` | Money of the manual proposal | - |
| `workbench-group` (`data-group-id`), `workbench-group-state` | the selected/claimed match group panel and its StatusChip | 9 |
| `workbench-approve` | Approve (disabled for the proposer, with tooltip and `workbench-approve-reason` text); keyboard `a` | 9 |
| `workbench-reject`, `workbench-reject-reason`, `workbench-reject-confirm` | Reject (keyboard `r`), its reason field and confirm button | - |
| `workbench-claim`, `workbench-release` | claim this one / release the lease | - |
| `workbench-claim-next` | Claim next (`POST /api/match-groups/claim-next`); keyboard `n` | 9 |
| `workbench-clearing-journal` | link to the clearing journal, shown once `BankLineMatched:{groupId}` has a `journalId` (polls `GET /api/business-events?sourceId=<groupId>&eventType=BankLineMatched`) | 9 |
| `workbench-journal-pending` | spinner while the journal is not posted yet | - |
| `workbench-queue`, `workbench-queue-<matchGroupId>` | review queue (PROPOSED, not ambiguous) | - |
| `workbench-ambiguous-list`, `workbench-alternatives`, `workbench-alternative-<n>`, `workbench-resolve-<n>` | ambiguous cases and their solutions; resolve = propose that solution with `resolvesMatchGroupId` | - |
| `workbench-auto-match-progress` | auto-match progress from SSE topic `matching` (`auto-match.progress`) | 8 |
| `workbench-stream` (`data-status`) | SSE connection state | - |
| `workbench-account`, `workbench-filter`, `workbench-filter-<all\|open\|unmatched\|proposed\|matched\|categorized>`, `workbench-search`, `workbench-lines-more` | filters and paging (default filter `all`) | - |
| `workbench-filter-leftover`, `banking-ai-select-<bankLineId>` | the Leftovers filter (`leftover=true`) and the checkbox of a line (1-25) | R3 B |
| `banking-ai-suggest-button` | Suggest matches (AI), inside `data-ai-control`; opens `ai-trace-drawer` with the run | R3 B |
| `banking-ai-suggestion` (`data-state` valid / rejected / none / fallback / superseded) | the line's latest AI result, with `ai-badge` and `banking-ai-trace-link` | R3 B |
| `banking-ai-evidence` (`<mark>` per quote), `banking-ai-explanation`, `banking-ai-rejection` (`data-reason`) | the quotes in the narration, Java's explanation (struck through when refused), the validator's reason | R3 B |
| `banking-ai-proposal-chip` | "AI suggestion · requested by <name>" on the group panel (a record, no `data-ai-control`) | R3 B |
| `workbench-queue-ai-only` | Claim next takes AI proposals only (`actorKind=AI`); shown when one waits | R3 B |

Keyboard: `a` approve, `r` reject, `n` claim next (global on the page, not inside inputs); arrows / `j` `k` / Home /
End move within each list; Enter or Space activates.

## Money accounts and bank rules (screen 12)

| Test id | Element | Step |
|---|---|---|
| `money-accounts-table`, `money-accounts-row-<code lower>` | accounts (`pcb-egp`, `dtb-egp`) | - |
| `money-accounts-balance-<code lower>` | last closing balance (Money) | - |
| `money-accounts-reconcile-<code lower>` | link to screen 13 for the account | - |
| `bank-rules-table`, `bank-rules-row-<ruleId>`, `bank-rules-state-<ruleId>` | rule versions | - |
| `bank-rules-new`, `bank-rules-new-version-<ruleId>`, `bank-rules-drawer`, `bank-rules-save` | create a DRAFT version | - |
| `bank-rules-activate-<ruleId>`, `bank-rules-activate-confirm` | activate (If-Match) | - |

## Reconciliation statement (screen 13)

| Test id | Element | Step |
|---|---|---|
| `reconciliation-account`, `reconciliation-as-of` | account select, as-of date (URL `?account=&asOf=`) | - |
| `reconciliation-summary`, `reconciliation-state` (`data-state` RECONCILED / UNEXPLAINED) | the statement | - |
| `reconciliation-bank-balance`, `reconciliation-bank-not-in-book` (negative), `reconciliation-book-not-in-bank`, `reconciliation-book-balance`, `reconciliation-unexplained` | Money figures | - |
| `reconciliation-bank-group-<type lower>` | outstanding bank lines by type (reason, else line state) | - |

## Decisions (web lane)
- The review queue is derived from `GET /api/bank-lines?state=PROPOSED` (non-ambiguous groups), since the API has no
  list of match groups; Claim next uses the server's queue.
- Approve claims the proposal first (`POST /api/match-groups/{id}/claim`, If-Match) when the caller holds no lease,
  then decides through `POST /api/approval-requests/{approvalRequestId}/decisions` with `If-Match: approvalVersion`.
- The proposer's Approve is disabled whatever their permissions (segregation of duties), with a tooltip and the same
  text visible below the buttons (`aria-describedby`).
- Connector lines show only the selected line's group, so the tour's count is exact.
- Manual allocation: picked candidates take what is left of the bank amount in pick order, signed like the line.
- `testing.tsx` (render helper, fetch mock, `FakeEventSource`) and `fixtures.ts` are test-only and are also used by
  the providers and disputes tests.

## R2a additions (OPS lane)

No new screen element yet: `bankingApi.upsertAccount` (PUT `/api/money-accounts/{id}`, cash box with custodian) and
`bankingApi.codeLine` (POST `/api/bank-lines/{id}/coding`, validated client-side by `coding-model.ts`) are wired for
the money-account form and the coding drawer. Reserved ids for them: `money-accounts-cash-balance-<code>`,
`money-accounts-new-cash-box`, `bank-line-coding-drawer`, `bank-line-coding-category`, `bank-line-coding-save`.
