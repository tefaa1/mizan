# Statement intake: test ids (screens 7, 8, 9)

Qualifiers follow SPEC 7: ids as they are (uuids), codes and business keys kebab-cased with `q()`
(`web/src/features/intake/testids.ts`, the same function as the tour's `q`).

## Screen 7, Import center (`/app/imports`)

| Test id | Element | R1 tour step |
|---|---|---|
| `imports-upload-input` | the real `<input type="file">` (visually hidden inside the drop zone); a change uploads at once with a new `Idempotency-Key` | 5, 6, 7, 8, 11 |
| `imports-upload-button`, `imports-dropzone` | "Choose file" (opens the chooser) and the drag-and-drop zone | - |
| `imports-upload-kind`, `imports-upload-counterparty` | optional hints sent as `kind` / `counterpartyPartyId` query parameters; the kind picker lists every R2 kind (`UPLOAD_KINDS`: CASH_COUNT, CARD, WALLET, PAYOUT, MARKETPLACE, PAYROLL, STOCK_SNAPSHOT, ISSUED_DOCUMENTS, AD_SPEND, BALANCE_REPORT besides the R1 five); the mapper still offers the R1 five | - |
| `imports-row-<fileId>` | the file's table row (also the existing file after a duplicate upload, highlighted) | 5, 6, 7 |
| `imports-state-<fileId>` | the file's StatusChip: `data-state` = `ImportFileState`, `data-tone` (`NEEDS_MAPPING` is `negative`: "Baseline failed: needs mapping") | 6 |
| `imports-oracle-<fileId>` | the oracle badge cell; for VERIFIED/PUBLISHED files it reads "Summary totals match" (SUMMARY_TOTALS) | 5 |
| `imports-duplicate-notice` | "… was already imported on …" after a 200 `duplicateOf` answer | 5 |
| `imports-map-<fileId>` | link to the mapper, on NEEDS_MAPPING (and mappable REJECTED) rows | 6 |
| `imports-statement-link-<fileId>` | "Open statement" on PUBLISHED rows | - |
| `imports-live` | SSE status (`data-stream` = open, connecting, reconnecting, idle); topic `ingestion`, event `file` | 8 (stream) |
| `imports-tab-files`, `imports-tab-statements`, `imports-statement-<statementId>` | tabs and statement rows (Enter opens screen 9) | - |
| `imports-filter-state`, `imports-filter-kind`, `imports-search` | list filters (URL `?state=&kind=&q=`) | - |
| `imports-detail`, `imports-request-spot-check` | the file drawer (Enter on a row) and case-A spot check | - |

## Screen 8, Template mapper (`/app/imports/:id/map`)

All pickers are native `<select>` elements: `choose()` in the tour takes the `selectOption` branch, which matches the
option **value or its visible label**.

| Test id | Element | R1 tour step |
|---|---|---|
| `mapper-baseline` | the red baseline-failure banner (`data-tone="negative"`) for NEEDS_MAPPING / REJECTED files | 6 |
| `mapper-grid` | the kit SpreadsheetGrid: row headers `[data-pos="<row>:-1"]` toggle header rows, column headers `[data-pos="-1:<col>"]` select the column (single selection) and carry `data-mapped="true"` once bound | 6 |
| `mapper-sheet-<q(sheet)>`, `mapper-use-sheet` | sheet tabs; other sheets are shown read-only until "The lines are on this sheet" | - |
| `mapper-field` | field of the selected column. Values are `CanonicalField` codes; labels: AWB, Order number, Delivery date (`EVENT_DATE`), Status, COD amount, Delivery fee, COD collection fee (`COD_FEE`), Return fee, Refusal fee, VAT, Net amount | 6 |
| `mapper-date-format` | values `DMY`, `YMD`, `MDY`, `EXCEL_SERIAL_1900`, `EXCEL_SERIAL_1904`; labels `dd/MM/yyyy`, `yyyy-MM-dd`, `MM/dd/yyyy`, … | 6 |
| `mapper-digit-set` | `AUTO`, `LATIN`, `ARABIC_INDIC` (label "Arabic-Indic (٠-٩)") | 6 |
| `mapper-decimal-separator`, `mapper-thousands-separator` | follow the mapped columns until changed (Nile V2: `ARABIC` / `ARABIC`) | - |
| `mapper-sign-convention` | `SIGNED`, `PARENTHESES` (label "In parentheses ((22.96))"), `TRAILING_MINUS`, `DEBIT_CREDIT` | 6 |
| `mapper-summary-sheet` | value = the sheet name (`ملخص`); empty = the data sheet | 6 |
| `mapper-summary-<q(key)>` | the cell input (CELL source, the default) of a statement value or total; **key = the DSL code**: `statement-ref`, `statement-date`, `period-start`, `period-end`, `line-count`, `cod-total`, `fees-total`, `vat-total`, `net-total` (more behind "More values and totals") | 6 |
| `mapper-summary-source-<q(key)>`, `mapper-summary-value-<q(key)>` | the source kind picker and the value the locator reads now | - |
| `mapper-check` | "Check against the file": `POST /api/import-files/{id}/mapping` (draft created on the first check, updated after) | 6 |
| `mapper-live` | live preview switch (on by default: a check 0.9 s after the last change, requests serialized) | - |
| `mapper-oracle` | verdict StatusChip, `data-state` = `PASSED` / `SPOT_CHECK_REQUIRED` / `FAILED` / `NOT_RUN` | 6 |
| `mapper-totals`, `mapper-preview`, `mapper-sample-lines`, `mapper-row-errors` | the preview of the last check | - |
| `intake-ai-draft-button` | "Draft with AI" (inside `AiControl`, only for NEEDS_MAPPING and fewer than 3 attempts): `POST /api/import-files/{id}/template-draft`, opens `ai-trace-drawer` | R3 5 |
| `intake-ai-proposal-banner` | a DRAFTED proposal, with `ai-badge`, `intake-ai-oracle` (`data-method`), `intake-ai-cost` and `intake-ai-trace-link` | R3 5 |
| `intake-ai-draft-failed` | a FAILED draft with its reason (`data-reason`) above the manual mapper | R3 |
| `intake-mapper-binding-chip` | a bound column quoted as the file prints it (`data-field`, `data-cells="G1 G2"`), from `preview.bindings`; hover or focus selects the column | R3 5, 6 |
| `mapper-activate` | `POST /api/templates/{id}/activate` with `If-Match` = the draft's `version`; enabled only for a PASSED check of the current mapping | 6 |
| `mapper-spot-check` | case B spot check (UNVERIFIED preview) | - |
| `mapper-activated`, `mapper-file-state`, `mapper-open-statement` | after activation: the file's state (SSE + poll) and a link to its statement | - |
| `mapper-problems`, `mapper-counterparty`, `mapper-kind`, `mapper-name`, `mapper-base`, `mapper-bindings`, `mapper-binding-<q(field)>`, `mapper-value-map-<q(field)>` | form details | - |

The counterparty is guessed from the file name (`nile-statement-…` → NILE) and the Arabic status texts are mapped from
the value map of the ACTIVE old Nile layout, so the tour's step 6 needs no extra clicks for them.

## Screen 9, Statement detail (`/app/statements/:id`)

| Test id | Element | R1 tour step |
|---|---|---|
| `statement-fee-expected-<q(awb)>-<q(feeType)>`, `statement-fee-charged-<q(awb)>-<q(feeType)>` | `<Money>` of an overcharged fee (charged > expected), in the "Fee checks that failed" panel (not virtualized); feeType is the key of `SettlementLineView.fees` (e.g. `delivery`, `cod-collection`) | 6 |
| `statement-fee-checks`, `statement-fee-<q(awb)>-<q(feeType)>` | the panel and its rows | - |
| `statement-diff` | the revision diff section (shown when the statement revises another) | 7 |
| `statement-diff-row-<q(awb)>` | one row per added, removed or changed line (`data-change`); exactly one per change | 7 |
| `statement-diff-summary`, `statement-diff-filter` | counts and net change; change filter | - |
| `statement-state` | statement StatusChip (`data-state` = `StatementState`) | - |
| `statement-lines`, `statement-line-<lineNo>` | lines table | - |
| `statement-settlement`, `statement-settlement-<q(awb)>`, `statement-only-exceptions`, `statement-footing` | settlement tab | - |
| `statement-history`, `statement-revision-<n>`, `statement-superseded-by` | revisions | - |

## Notes for the tour (`e2e/tours/r1-cod-order-to-cash.spec.ts`)

- `S.mapper.summaryCell(field)` must be called with the DSL keys (`STATEMENT_REF`, `PERIOD_START`, … `NET_TOTAL`),
  not camelCase (`q('statementRef')` gives `statementref`).
- `NILE_V2_MAPPING` field values: use the `CanonicalField` codes (`AWB`, `ORDER_NUMBER`, `EVENT_DATE`, `STATUS`,
  `COD_AMOUNT`, `DELIVERY_FEE`, `COD_FEE`, `RETURN_FEE`, `REFUSAL_FEE`, `VAT`, `NET_AMOUNT`); the planned
  `fee.DELIVERY`-style values do not exist. The labels already match. `dateFormat` value is `DMY`.
- Fee test ids use the fee keys the settlement API returns (`fees` map); the tour already passes those keys.
- The mapping response is `{template, preview}`: the oracle verdict is `preview.outcome` (`VERIFIED`) and the
  template id is `template.id`.
