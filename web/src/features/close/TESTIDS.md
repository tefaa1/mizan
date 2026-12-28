# Close: test ids (screen 35: `/app/close`, `/app/close/:periodId`, `/app/close/:periodId/late-postings`, `/app/recurring-journals`)

`/app/close` redirects to the earliest REGULAR period that is not CLOSED (`GET /api/periods`).

## Checklist (`/app/close/:periodId`, C1-C4)

| Test id | Element | R2b tour step |
|---|---|---|
| `close-period-status` | period StatusChip, `data-state` = OPEN, SOFT_CLOSED, CLOSED, REOPENED | 4, 7 |
| `close-period-version`, `close-count` | period version (If-Match of C4) and close count text | 4, 7 |
| `close-period-picker` | select of the REGULAR periods | - |
| `close-run-checks` | Run checks (C2 `CHECKS`; needs `close:prepare`, hidden for CLOSED periods) | 1, 4 |
| `close-task-<taskKey>` | a task row | - |
| `close-task-state-<taskKey>` | task StatusChip, `data-state` = task state | 4 |
| `close-check-<checkKey>` | the last-check cell of a CHECK task | 4 |
| `close-check-status-<checkKey>` | check StatusChip, `data-state` = PASS, FAIL, WARN, PENDING, NOT_APPLICABLE | 1, 4 |
| `close-check-violations-<checkKey>` | violation count text (only when > 0) | 4 |
| `close-check-evidence-<checkKey>` | opens the evidence drawer `close-evidence-drawer` with rows `close-evidence-row-<id>` (link by kind) | 1 |
| `close-procedure-accruals`, `close-procedure-fx-revaluation`, `close-procedure-inventory-true-up` | run a procedure (C2), on the PROCEDURE task row until it is DONE or WAIVED | 4 |
| `close-task-start-<taskKey>`, `close-task-done-<taskKey>` | C3 IN_PROGRESS (procedure, manual) and DONE (manual) | - |
| `close-task-waive-<taskKey>` | request a waiver (C3 WAIVED: reason in `close-reason`, confirm `close-task-confirm`; 202 with a CLOSE_WAIVER request) | - |
| `close-readiness-soft-close`, `close-readiness-close` | readiness, `data-ready` = true/false, blockers in `title` | 4 |
| `close-soft-close`, `close-close`, `close-reopen` | C4 buttons (by status and permission); each opens a ConfirmDialog with `close-reason` and `close-confirm` | 4, 7 |
| `close-balances-recomputed` | after a CLOSE: `data-recomputed` = `balances.recomputed` | 7 |
| `close-notice` | result line (procedure state, "Approval requested" for waiver and reopen) | 7 |
| `close-late-postings-link` | link to the late postings page with the count | 5 |

## Late postings (`/app/close/:periodId/late-postings`)

| Test id | Element | Step |
|---|---|---|
| `close-late-postings` | table of `GET /api/journals?late=true&originalPeriodId=<id>` | 5 |
| `close-late-posting-<journalId>` | one late journal row (Enter opens the journal) | 5 |

## Recurring journals (`/app/recurring-journals`, C5-C7)

| Test id | Element |
|---|---|
| `recurring-new` | opens the create drawer `recurring-drawer` (`journals:create`) |
| `recurring-form-<field>`, `recurring-form-submit` | drawer fields (code, nameEn, nameAr, kind, currency, dayOfPeriod, effectiveFrom, debit, credit, amount, autoReverse) and submit (C6) |
| `recurring-row-<code>-<revision>` | a template row |
| `recurring-activate-<code>`, `recurring-retire-<code>` | C7 (`journals:approve`; Activate hidden for the maker) |
