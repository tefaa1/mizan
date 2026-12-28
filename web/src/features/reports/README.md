# Reporting lane web folders (cockpit, reports, exports, proof)

Decisions taken in the R1 build phase (web side of SPEC 5.8 and 8.1):

- The reporting DTOs were not in `web/src/api/openapi.json` when the screens were built, so `api-types.ts` defines
  them locally, named after the SPEC 5.8 resources and close to `e2e/support/contracts.ts` (TODO: replace with
  `schema.d.ts` after integration; every screen imports them from this one file). Assumed shapes, in short:
  `Cockpit {asOfDate, currency, tiles[{key, amountMinor?, count?, currency?, hint?, label?}]}`;
  `WaterfallReport {period?, from?, to?, currency, totalMinor, bands[{key, amountMinor, count?, drillDown?}]}`;
  `CashAtCourierAging {asOfDate, currency, totalMinor, buckets[], providers[]}`; `StatementOfAccount`;
  `ReconciliationStatus {rows[GROUPING SETS over source, strategy]}`; `ExportJob {..., tieOut {matches, rows, excluded?}}`;
  `JournalFeedEntry` in a `CursorPage`.
- Tile keys and waterfall band keys are kebab-case and are the test-id qualifiers (`cockpit-tile-<key>`,
  `[data-bar="<band key>"]`). The UI never computes a tile or band amount; unknown keys render with the API's label.
- `GET /api/reports/waterfall` without `period` is the to-date waterfall (the cockpit uses it; the tour reads its
  `unexplained` band as the gap).
- Pickers are a local `NativeSelect` (native `<select>`): keyboard and phone friendly, and the tour's `selectOption`
  works. Candidate for the kit.
- The statement-of-account CSV is built in the browser from the API answer with formula escaping (`csv.ts`, the twin
  of `CsvSafe`); the export CSV is the server's document (`/api/documents/{id}/content`).
- Exports: "Run export" sends an `Idempotency-Key`; the detail polls until `documentId` and `tieOut` exist. In
  Finance-ops mode the screen lists the excluded journal kinds (API list, else the SPEC 5.8 three).
- Proof: renders only `/proof/proof.json` and the live `GET /api/invariants` (401 = signed out, shown as a hint). One
  gauge per check id; `data-violations` is live when signed in, else the seed artifact. Null values show "missing" with
  the script's note. `stamp.generated` false shows "No artifacts yet" and no artifact numbers (the live sandbox check
  still shows for a signed-in visitor). Strings go through `tp()` so the page works before the folder is registered.
