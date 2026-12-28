# Payables: test ids (B1 `/app/bills`, B5 `/app/payment-runs`, B6 `/app/payment-runs/:id`)

| Test id | Element | R2a tour step |
|---|---|---|
| `nav-bills`, `nav-payment-runs` | sidebar entries (`payables:read`) | 4, 5 |
| `payables-tab-bills`, `payables-tab-runs` | tabs | - |
| `bills-table`, `bills-row-<number>` | bills list | 4 |
| `bills-state-<STATE or ALL>` | state filter tabs | 4 |
| `bills-state-chip-<number>` | StatusChip, `data-state` = bill state | 4 |
| `runs-propose` | Propose run (`runs:prepare`; PUT with If-None-Match `*`), then opens the run | 5 |
| `runs-table`, `runs-row-<number>` | runs list | 5 |
| `run-state` | StatusChip, `data-state` = run state | 5 |
| `run-action-SUBMITTED`, `run-action-FILE_GENERATED`, `run-action-RELEASED` | next step (If-Match; RELEASED sends the current file hash) | 5 |
| `run-file-sha` | the current file's SHA-256 | 5 |
| `run-payments`, `run-payment-<number>`, `run-total` | payments of the run and total | 5 |
