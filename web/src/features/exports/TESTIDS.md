# Exports test ids (screen 22, `/app/exports`)

Pickers are native `<select>` (the tour's `choose()` uses `selectOption`). After "Run export" the new export opens in
the detail panel (`?export=<id>`), which polls `GET /api/exports/{id}` until the file and tie-out are there.

| Test id | Element | Tour step |
|---|---|---|
| `exports-target` | target `<select>`, values `GENERIC_CSV`, `ZOHO_BOOKS_JOURNAL_CSV` (R2b) | 13 |
| `exports-period` | period `<select>`, value `2026-11` (OPENING not offered) | 13 |
| `exports-run` | "Run export" (POST /api/exports with an Idempotency-Key) | 13 |
| `exports-tieout-<exportId>` | tie-out result chip of the selected export: `data-state` `MATCHES` ("Ties out") / `DIFFERS` / `PENDING` | 13 |
| `exports-scope` | scope `<select>`: `SUBLEDGER` (default) or `FULL` (Books mode; 409 `books_mode_required` otherwise) | R2b 8 |
| `exports-checksum` | SHA-256 of the export just run (`data-checksum` = full hex) | R2b 8 |
| `exports-reused` | shown when the answer is `reused: true` (closed period already exported for this close, `c{close_count}`) | R2b 8 |
| `exports-result` | the run result line | (optional) |
| `exports-page` | page root | (optional) |
| `exports-detail-<exportId>` | detail panel | (optional) |
| `exports-state-<exportId>` | export state chip (`QUEUED`, `RUNNING`, `READY`, `FAILED`) | (optional) |
| `exports-tieout-result` | tie-out sentence, `data-state` as above | (optional) |
| `exports-tieout-row-<accountCode>` | tie-out row per control account (exported, Mizan balance, difference as `Money`) | (optional) |
| `exports-excluded`, `exports-excluded-<kind>` | journals left out in Finance-ops mode (`banklinematched`, `banklinecategorized`, `opening-balance-clearing`) | (optional, 13) |
| `exports-detail-checksum`, `exports-detail-download` | full SHA-256, CSV download link (`/api/documents/{id}/content`) | (optional) |
| `exports-row-<exportId>`, `exports-row-tieout-<exportId>`, `exports-download-<exportId>` | export list row, its tie-out chip, its download link | (optional) |
| `exports-feed`, `exports-feed-start`, `exports-feed-request`, `exports-feed-next-cursor` (`data-cursor`), `exports-feed-row-<journalId>` | journal feed demo | (optional) |
