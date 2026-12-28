# e2e

Playwright tests that drive the real stack (web, API, Postgres) the way a visitor does.

| Folder | What |
|---|---|
| `tests/` | Platform and skeleton specs; `helpers.spec.ts` pins the pure helpers (no browser). |
| `tours/` | Release acceptance tours (PRODUCT 11), one test each. R3's file holds three tagged groups: `@mock`, `@off` and `@record`. |
| `support/` | Typed helpers; `support/index.ts` re-exports them. |

## Running

Every command that runs tests is heavy: start it through the machine's slot limiter, `bash /d/Freelance/_shared/heavy.sh <command>`.

**Locally, the demo gate** (from the repo root). It brings the compose stack up from a clean state, waits until the API is ready, installs these dependencies if they are missing and runs the AI matrix on the installed Microsoft Edge (project `edge`, no browser download): everything with AI off, then, after a restart of the api, the R3 tour in mock mode. After each run `scripts/assert-ai-silence.sh` checks the AI rows in the database, and `artifacts/tour-matrix.json` collects the results for the Proof page. `GATE_MODES=off` or `GATE_MODES=mock` runs one half:

```bash
bash /d/Freelance/_shared/heavy.sh bash scripts/demo-gate.sh
```

**In CI**, the same script with the Chromium project (CI installs the browser first with `npx playwright install --with-deps chromium`):

```bash
PW_PROJECT=chromium bash scripts/demo-gate.sh
```

**Against a stack that is already up** (no reset; `MIZAN_BASE_URL` defaults to `http://localhost:3002`), from `e2e/`:

```bash
bash /d/Freelance/_shared/heavy.sh npx playwright test --project=edge --grep-invert "@mock|@record"   # everything, stack with APP_AI_MODE=off
bash /d/Freelance/_shared/heavy.sh npx playwright test --project=edge --grep @mock         # the R3 tour, stack with APP_AI_MODE=mock
bash /d/Freelance/_shared/heavy.sh npx playwright test --project=edge --grep @r1           # the R1 tour only
bash /d/Freelance/_shared/heavy.sh npx playwright test --project=edge --retries=0 --trace=retain-on-failure --headed tours/
```

Light checks that run no test: `npx tsc --noEmit` and `npx playwright test --list`.

Things to know:

- **One worker, one sandbox per test.** Sandbox creation is limited to 10 per client IP per hour. The platform spec claims 2 and the R1 tour 2 (sign-in and "Reset demo"); a retry claims them again. Repeated local runs can reach the limit: wait, or start the stack again.
- **Retries.** One retry, so a failure leaves a trace (`trace: on-first-retry`). A test that passes only on the retry still fails the run (`failOnFlakyTests`): the gate never hides a flaky step. Use `--retries=0 --trace=retain-on-failure` while iterating.
- **Timeouts.** Specs 2 minutes, the R1 tour 25 minutes. `expect` waits 30 s because many screens update from SSE pushes after background jobs; API waits for jobs (`eventually`) allow 90 s.
- **AI modes.** Compose passes `APP_AI_MODE` through; start the stack with the mode the tests need. The R3 groups fail on the wrong stack. The `@mock` run also needs `APP_AI_FEATURES_MATCH_SUGGEST=true` and `APP_AI_MOCK_PREFER=authored` (the gate sets both). `@record` is the owner's recording session (`scripts/ai-record.sh`), never part of a gate.
- **Reports.** The mock run writes `playwright-report/mock/`, `artifacts/playwright-report-mock.json` and `test-results/mock/`. `playwright-report/` (HTML, `npx playwright show-report`), `artifacts/playwright-report.json` (read by `scripts/proof-artifacts.sh` for the Proof page's test counts) and `test-results/` (traces, screenshots). A `--list` run writes no report file. All three are git-ignored.
- **Video.** Off for `edge` (it needs a separate ffmpeg download); `chromium` records on the first retry.
- **Locale.** Browser locale `en-GB` and time zone `Africa/Cairo`, the entity's zone.

## Helpers (`support/`)

| Helper | Module | Does |
|---|---|---|
| `openDemo(page, persona)` | session | Landing page, "Open the demo", the persona's card; asserts a `SANDBOX` session and returns `GET /api/auth/me`. Clears cookies first, so it always claims a new sandbox. |
| `switchPersona(page, persona)` | session | Header persona menu; asserts the same sandbox. The screen stays (pages the role may not open show no-access). |
| `resetDemo(page)` | session | Header "Reset demo" and its confirmation; asserts a new sandbox with the same persona. |
| `api(page)` | api | The API with the browser's session cookie: `get`, `getVersioned` (ETag), `post`, `put`, `upload` (multipart), `request`, `raw`, `download`. Writes send the CSRF pair (`X-XSRF-TOKEN` from the `XSRF-TOKEN` cookie, primed by a GET, refreshed once on a 403). Options: `ifMatch` (quoted), `idempotencyKey` (`true` makes a UUID), `entity`, `query`, `expectStatus`. Failures throw `ApiError` with the problem's `code`. |
| `listAll`, `listPages`, `findFirst` | api | Any list shape: array, `PageResponse` or `CursorPage`. |
| `responseOf(page, method, path, action)` | api | The API answer behind a UI action (e.g. the import file an upload created). |
| `assertAiOff(page)`, `expectNoAiControls(page)` | ai | `GET /api/meta/ai` equals `{"mode":"off"}` and neither `[data-ai-control]` nor `[data-ai-admin]` is rendered (ADR-014). First call of every tour of the AI-off run; from then on every screen is watched and the count goes into the tour matrix. |
| `mapNileHardLayout(page, fileId)` | mapper | Maps Nile's new layout by hand on the open mapper and checks it (R1 step 6, R3 step 6). |
| `aiRun`, `uploadBankStatement`, `approveMatchWithKeyboard`, `heroExpected` | r3 | The R3 tour's readers and steps. |
| `demoFile(api, name)` | files | A sample file of the story from `GET /api/demo/files/{name}`, in memory. |
| `uploadFile(page, testId, file)` | files | A path or in-memory file into the `<input type="file">` with that test id, a drop zone holding one, or a button that opens the file chooser. |
| `advanceClock(api, businessDays)`, `getClock(api)` | clock | `POST /api/demo/clock/advance` (1..30, admin only) and `GET /api/demo/clock`. |
| `addBusinessDays`, `businessDaysBetween`, `isBusinessDay` | calendar | Business-day arithmetic on the seeded EG calendar (Friday-Saturday weekend, 2026-2027 holidays). |
| `openSse(page, topics)`, `waitForSse(page, topic, predicate, { action })`, `sseData` | sse | A test-side subscription to `GET /api/events` with the page's session: snapshots, then `ready`, then live events; `waitFor` also sees events already received. |
| `axeCheck(page, name)` | axe | axe with WCAG 2.2 AA tags; serious or critical violations fail (soft by default, so the tour reports every screen); all findings are attached as `axe-<name>.json`. |
| `csvCellsSafe(text)` | csv | Cells a spreadsheet would run as a formula: first character `=`, `+`, `-` or `@` (also tab, CR) without the escaping `'`. Strict by default; `{ allowPlainNumbers: true }` lets plain signed numbers through. Also `parseCsv`, `csvRecords`. |
| `parseMoney`, `formatMoney`, `formatAmount`, `formatInputAmount`, `sumMinor` | money | Rendered amounts (codes, grouping, U+2212 minus, parentheses, Arabic-Indic digits) to exact minor units and back. No floats. |
| `readMoney(locator)`, `expectMoney(locator, minor)` | ui | The amount a `<Money>` shows, from `data-minor` and `data-currency` (never the visible text). `expectMoney` polls. |
| `expectState(locator, STATE)`, `clickAndFollow(page, locator)` | ui | A status by its `data-state` (the API code); a click that may open a new tab. |
| `eventually(read, accept)`, `eventuallyFind(read, predicate)` | wait | Waiting for background jobs through the API, with the last value in the failure message. |
| `SEED`, `PERSONAS`, `SAMPLE_FILES`, `ROUTES`, `SHELL` | seed, routes, selectors | Story facts, routes and the shell's test ids. |

`contracts.ts` types the API answers the tours read: GENERATED aliases of `web/src/api/schema.d.ts` (generated from the backend's OpenAPI document), MIRRORED wire shapes where the document is loose (problem+json members, outbox attachments, SSE payloads, template value sources), SPEC shapes with no controller yet (`/api/meta/ai`, `/proof/proof.json`) and ASSUMED reporting shapes (cockpit, waterfall, cash-at-courier aging, exports), which are not in the document yet. Readers use only query filters the document defines; where none exists they page through the list and match on the client.

## Selector convention

- Tests act through `data-testid` only: kebab-case `<feature>-<element>[-<qualifier>]` (SPEC 7), for example `golive-run-tieouts`, `workbench-claim-next`, `imports-upload-input`, `approvals-approve-<requestId>`. Qualifiers are ids as they are (uuids) or business keys in kebab case (`SWF-2026-10` is `swf-2026-10`).
- Each feature lists the ids the tour needs in `web/src/features/<feature>/TESTIDS.md`, with the step that uses them.
- Text is asserted only where the product names it ("Simulated data", "Summary totals match"); it never locates a control.
- States: status chips carry the API code in `data-state`; `expectState` reads it. `<Money>` carries `data-minor` and `data-currency`; `expectMoney` reads them.
- Kit attributes the tests read: `SpreadsheetGrid` cells `data-pos="row:col"` (headers `-1:col`, row headers `row:-1`) and `data-mapped`; `ConnectorLines` `connector-svg` with one `g[data-connection]` per line; `Waterfall` `figure[data-balanced]` and `[data-bar=<key>]`; `StatusChip` `data-tone`; `PrintLayout` `data-print-lang`.
- Shell ids (SPEC 7): `current-persona` (`data-persona`), `switch-persona-<key>`, `business-date` (`data-date`), `advance-clock`, `reset-demo`, `tenant-badge` (`data-kind`), `nav-<id>`; see `SHELL` in support/selectors.ts.
- The R1 tour keeps every selector it uses, plus the keyboard shortcut and data attributes, in one `SELECTORS` object at the top, every group CONFIRMED against `web/src/features/*/TESTIDS.md` (integration phase, 2026-12-16).

## The R1 tour

`tours/r1-cod-order-to-cash.spec.ts` is one test whose 15 `test.step` titles are PRODUCT's step text verbatim. It was written before the feature screens and aligned with the merged contracts afterwards:

- API assertions follow SPEC: states and state machines, event keys (`GoLiveApproved:{entityId}`, `OrderDelivered:{shipmentId}`, `RemittanceVerified:{statementId}`, `StatementRevised:{statementId}`, `BankLineMatched:{matchGroupId}`, `ClaimRecovered:{recoveryId}`), view columns, the invariants endpoint and the permission matrix.
- Response shapes come from `web/src/api/schema.d.ts`; only the reporting endpoints (cockpit tiles, waterfall bands, aging total, export tie-out) are still ASSUMED, read in the tour's "API readers" section.
- Refusals assert exact problem codes: 428 `if_match_required`, 412 `stale_version` (with `currentVersion`), 409 `segregation_of_duties` (with `rule` `maker_cannot_decide` for a self-approval).
- Every selector and the mapper's option labels are reconciled with the screens; the tour is green on the compose stack (`scripts/demo-gate.sh`). The mapper's verdict chip shows `PASSED` (its own vocabulary, intake TESTIDS.md) when the API's oracle outcome is `VERIFIED`.

Choices the tour makes where the documents leave room:

- Step 8 records the cockpit gap before the bank import; step 14 expects it to have fallen by the matched bank credits plus the amount recovered on the claim (`expectedGapDropMinor`, one function to adjust).
- Step 10 applies the CSV rule strictly to the evidence CSV (a cell starting with `-` fails even if it is a number); step 13 lets plain signed numbers through in the journal export, where they are amounts.
- Step 12 expects each exception whose deadline falls inside the 10 business days to reach `WRITE_OFF_REQUESTED` with a pending approval request whose subject is the exception.
- Step 13 exports November 2026, the first month after cut-over.
- Personas follow the permission matrix and segregation of duties: the analyst creates the claim and records the response and the credit note, so the finance manager can accept the rejection; the admin only advances the clock.

**Release screenshots.** Set `MIZAN_SCREENSHOTS` to a folder (for example `D:/Freelance/mizan/docs/screenshots`) before
`scripts/demo-gate.sh` or `npx playwright test`; the R1 tour then saves 1440x900 PNGs after each step's assertions.
