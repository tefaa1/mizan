# Settings: test ids (screen 23, `/app/settings`)

| Test id | Element | R1 tour step |
|---|---|---|
| `settings-ai-state` | AI flag chip, `data-state="OFF"`; there is no AI control (no `data-ai-control`) | (1: the tour asserts no AI control anywhere) |
| `settings-entity`, `settings-mode` (`data-state` FINANCE_OPS / BOOKS) | entity facts | - |
| `settings-calendar`, `settings-weekend` (items carry `data-weekend`), `settings-holidays`, `settings-holiday-<date>` | business calendar | - |
| `settings-holiday-add`, `settings-holiday-dialog`, `settings-holiday-form`, `settings-holiday-submit` | add a future holiday (admin only) | - |
| `settings-matrix`, `settings-policy-<subjectType>` | approval matrix (read-only) | - |

## Decisions (web lane)
- The approval matrix is read-only in R1. Holidays after the business date can be added and removed by the admin
  (`PUT /api/entities/{id}/settings` with `If-Match` = the ETag of `GET /api/entities/current`; 412 reloads).
- The AI flag is static text: the contract has no `/api/meta/ai` yet and R1 has no AI (ADR-014).
| `settings-ai-link` | link to `/app/ai` (`data-ai-admin`; only while the installation has AI) |
