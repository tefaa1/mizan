# Go-live: test ids (screen 4, `/app/go-live`)

| Test id | Element | R1 tour step |
|---|---|---|
| `golive-state` | go-live state chip; `data-state` = `GoLiveDto.state` (NOT_STARTED, IMPORTED, TIED_OUT, APPROVED, POSTED) | 2 |
| `golive-run-tieouts` | "Run tie-outs" (`POST /api/go-live/tie-outs`; accountant, `golive:prepare`) | 2 |
| `golive-tieout-<checkId>` | one check's result chip; `data-tone` positive / negative / caution, `data-state` PASSED / FAILED / WARNING. The qualifier is `TieOutCheckDto.checkId` kebab-cased like the tour's `q()` (`CONTROL_ACCOUNT_ITEMS:1200` -> `control-account-items-1200`, `MONEY_ACCOUNT_BALANCE:PCB-EGP` -> `money-account-balance-pcb-egp`) | 2 |
| `golive-submit` | "Submit for approval" (`POST /api/go-live/submit`); enabled once TIED_OUT and no GO_LIVE approval is pending | 2 |
| `golive-submit-note` | optional note sent with the submission | - |
| `golive-approval-pending` | notice that the GO_LIVE approval waits for a decision | 2 |
| `golive-approve`, `golive-reject`, `golive-decision` | the approver's decision panel on this screen (finance manager); the tour approves in the inbox instead | (2) |
| `golive-opening-journal` | link to the opening journal, shown once POSTED | 2 |
| `golive-stepper`, `golive-files`, `golive-file-check-<importFileId>`, `golive-tieouts-<control\|money\|file>`, `golive-tieouts-result`, `golive-cutover`, `golive-rejected` | structure | - |

## Note for the integration phase
The tour skeleton reads `tieOut.key`; the generated contract (`TieOutCheckDto`) has no `key`, only `checkId`. Use
`S.golive.tieOut(tieOut.checkId)`.

## R2b (Books mode)
| Test id | Element | Tour |
|---|---|---|
| `golive-books-full-tb` | info callout above the steps for a BOOKS entity (`GET /api/entities/current` `mode`): upload a full trial balance; the missing part lands in Opening balance clearing (3900). Not a tie-out row, blocks nothing | r2b 12 row 36 |
