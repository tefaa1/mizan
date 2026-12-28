# R1 integration hand-over (after the build-phase merge)

Written by the build integrator on 2026-12-16, after the seven backend lanes and four web lanes were merged into
`backend/` and `web/`. Read with `docs/spec/lanes.md` and each module doc's "Seed hooks" section.

## 1. What is ready

- **Backend** (`backend/`): `./mvnw -B verify` is green on the merged tree: 469 unit tests (Surefire, 77 classes) and
  449 integration tests (Failsafe, 60 classes, Testcontainers). That includes ModularityTest, SqlContractTest,
  SqlViewContractIT, NonSuperuserMigrationIT, RowLevelSecurityIT, PrincipalIsolationIT, TenantCloneIT, AuthModeIT,
  MetaAiIT, OpenApiIT and OpenApiContractIT. Log: `backend/target/build-integrate.log`.
- **Spikes** are tagged `@Tag("spike")` (a: `SpikePostingIT`, c: `NileHardLayoutSpikeTest`, d: `SpikeDSubsetSumTest`).
  The pom profile `skip-spikes` (active while `groups` is unset) excludes them from the default Surefire and Failsafe
  runs. `bash scripts/spikes.sh` runs them with `-Dgroups=spike` and lists `target/artifacts/spike-*.json`. Spike b has
  no test yet.
- **API**: 102 REST operations under `/api` plus 2 SSE endpoints (`GET /api/events`, the diagnostic
  `GET /api/meta/sse-check`). Every SPEC section 5 endpoint exists and none throws `not_implemented`. Extra
  endpoints: jobs admin (3), `GET /api/approval-requests/{id}`, the deprecated `/api/audit`, `/api/meta/ping`,
  `POST /api/claims/{id}/lines/{exceptionId}/decision` and `POST /api/match-groups/{id}/claim`.
- **Schema**: 51 tables and 33 views (`target/artifacts/schema-inventory.json`): public 18 tables; ledger 8 tables and
  7 views; posting 1 and 1; tax 1 and 1; commerce 6 and 7; intake 4 and 3; settlement 3 and 3; banking 5 and 5;
  disputes 5 and 5; reporting 0 tables and 1 view. `rls-coverage.json`: 48 tables and 33 views are readable by
  `mizan_app`, 79 are covered, and 2 are documented exceptions (`public.tenant`, `public.work_item`). Uncovered is
  empty, and every view has `security_invoker = true`.
- **ADR-014/015**: `app.ai.mode` defaults to `off`. `compose.yaml` sets `APP_AI_MODE: "off"` and `APP_AUTH_MODE: demo`.
- **Web** (`web/`): `tsc` 0 errors, `npm run build` passes, vitest has 268 tests in 39 files, all green, and oxlint
  reports 0 errors (3 warnings in the design kit). The `proof` feature is registered (route `/proof`, messages in the
  catalog). The reporting types now come from `schema.d.ts`. `web/nginx.conf` serves `/proof` as the SPA; without that
  rule the `public/proof/` folder made nginx answer 403.
- **e2e**: `contracts.ts` uses the generated reporting types (no ASSUMED shapes left) and `tsc` is clean. The tour has
  never run against a stack.

## 2. Integrator changes in this pass

- `backend/pom.xml`: profile `skip-spikes`. I tagged spikes c and d (`@Tag("spike")`).
- `AuthModeIT`: the prod context now gets a TEST-ONLY data key, because commerce's `PiiCipher` correctly refuses the
  DEV-ONLY key in `app.auth.mode=prod`. The test had been failing with 7 errors for that reason.
- `application.yaml`: `springdoc.paths-to-exclude: /error` (Spring's error controller had leaked into the contract).
- `web/nginx.conf`: an exact `location = /proof`, and `client_max_body_size 26m` (it was 15m, below intake's 25 MB
  limit).
- `web/src/app/features.ts`, `web/src/i18n/catalog.ts`: register `proof`.
- `web/src/features/reports/api-types.ts` now holds aliases of the generated schemas. Drift fixes:
  - ExportJob has `createdBy` (a user id), not `createdByName`, so that row was dropped.
  - Waterfall bands have no `count` or `drillDown`.
  - The tile key is `in-transit`, not `cash-in-transit`, in the cockpit.
- `e2e/support/contracts.ts` and `e2e/tours/r1-cod-order-to-cash.spec.ts`: the generated reporting types, read with
  `present()`.

## 3. Seed hooks (build order for the seed builder)

Run everything with the SEED tenant bound, as SYSTEM, with the entity in scope (`EntityScope.runWithAll` /
`callWithAll`). Then drain the job queue.

1. Ledger (ledger.md 14a): `LedgerSetup.installEntity(entityId)`, then `TaxSetup.installCountryPack("EG")`, then
   `PostingRulesets.installSystemRulesets(entityId)`.
2. Settlement (settlement.md 14): `SettlementSeedApi.installSeedContracts(entityId)` once the PROVIDER parties exist
   (SWIFT, NILE, SHIPHUB, LOTUS, CANAL from V5/V7), and before any statement is published.
3. Intake (intake.md 14.1): `IntakeSeedApi.installSeedTemplates(sampleBytes)`. It installs 10 templates; Nile V2 stays
   out for tour step 6. Upload file names must carry a `yyyy-MM` token, because Swift and Nile take the period from the
   name.
4. Go-live: upload the go-live files with `IntakeApi.upload`, then go through tie-outs, submit, GO_LIVE approval, and
   posting. The GO_LIVE approval policy exists only for the seed tenant (V5).
5. Banking (banking.md "Seed hooks"): `BankingSeedApi.installSeed(entityId, 2026-11-01)`, after chart accounts
   1110/1120 and the PCB/DTB parties exist, ideally after OPENING_ITEMS is published.
6. Commerce (commerce.md 18): `ProductCatalog.upsertProducts` and `recordCosts`, then
   `ReferenceOrderBackfill.importReferenceOrders` (176 records), then `webhooks.jsonl` through `WebhookIntake`.
7. Upload the pre-tour statements with `IntakeApi.upload`. Publishing enqueues `settlement.process-statement` and
   `banking.process-statement`, which wakes `banking.auto-match`.
8. `LedgerSeedHooks.postPendingNow()`; its second call returns 0.
9. Disputes (disputes.md 16.2): `DisputesSeedApi.detect(2026-12-02)` once the opening CASH_AT_COURIER items are
   posted. It raises the Swift DNR trio (SW40319948, SW40319970, SW40320058).
10. Reporting (reporting.md 8): installs nothing. `ReportingApi.cockpit`, `waterfall`, `cashAtCourierAging` and
    `waterfallChecks` are there for `SeedStoryIT`.

Never inject demo-only platform beans (`Sandboxes`, `SandboxPool`, `ClockAdvanceService`, `DemoSessions`) from seed
code. They do not exist when `app.auth.mode=prod`.

## 4. Known gaps

- **Integration-phase tests not written**: `SeedStoryIT`, `SettlementTourIT`, commerce `MoneyJourneyIT` and
  `ConcurrencyIT`, the seed builder itself, and the Playwright R1 tour (never run).
- **Untested on seeded data**: the end-to-end chain from settlement to banking to a zero unexplained difference on the
  reconciliation statement. Also not yet seen on real shipments and open items: the disputes DNR and LOST_PARCEL
  detectors, and the `cash_at_courier_keys_known` invariant. The ITs skip that invariant.
- **Disputes** (disputes.md 17):
  - O-1: no endpoints to withdraw a claim, remove a draft line, mark NEGOTIATING or assign an owner.
  - O-3: GOODS recoveries and write-offs answer 409 `component_not_postable`, because there is no posting rule for
    them.
  - There is no recovery reversal.
- **Reporting**:
  - `fn_courier_flows` classifies a fixed list of event types. A new event type that touches 1200/1210/2100 makes
    `v_waterfall_check` non-zero.
  - The cockpit SSE is pushed on clock advances only.
  - Exports are synchronous.
- **Spike a** (posting throughput) reaches about 9.6k postings/s on a quiet machine, but only 1.4-2.6k/s when the other
  projects build at the same time. The target is 5k/s. Spikes are not part of the default build.
- **Intake**: two concurrent uploads of the same bytes with different Idempotency-Keys make one fail on the unique
  index; its retry answers 200 `duplicateOf` (D37). There is no SSE content test.
- **Web**:
  - Nothing has run against a live API; all tests mock fetch.
  - The integrations page derives its connectors from the inbox, because there is no `GET /api/connectors`.
  - The audit CSV export covers the loaded rows only.
  - The grant-role cap and validity are not sent.
  - The bank-rule retire control and money-account create/close are not built (no R1 endpoints).
- **Contract wording to settle**:
  - The oracle badge text: PRODUCT step 5 says "Summary totals match", intake.md says "Verified: footer totals". The
    tour asserts the API's `oracle.badge`.
  - `POST /api/claims/{id}/recoveries` documents 200 RecoveryDto in OpenAPI, but answers 201, or 202 for a lump sum.
    The tour accepts both.
- **Prod mode**:
  - `/api/demo/**` answers 401 without a session and 404 with one.
  - `PiiCipher` refuses to start with the DEV-ONLY `MIZAN_DATA_KEY`. Compose runs in demo mode, so this does not affect
    the stack.

## 5. Risks for the seed build and the tour

- **Posting cleanliness**: a FAILED business event has no retry endpoint in R1 (ledger D18). Any producer payload
  mismatch therefore leaves a permanent FAILED row and a non-zero invariant. Assert 0 FAILED after
  `postPendingNow()`.
- **Order matters**:
  - The go-live must post before the pre-cut-over statements are processed. Otherwise those AWBs overflow to
    `OVERPAY:` (ledger.md 15.5).
  - Contracts must be installed before statements are published.
  - Templates must be active before uploads.
- **Job ordering**: settlement and banking request intake transitions as jobs. Intake's `transition-statement` throws
  so the queue retries while the from-state is still ahead. Drain the queue until it is empty, not a fixed number of
  times.
- **Migrations**: ledger V13/V14 sit below other lanes' versions. A database migrated before this merge needs a fresh
  volume, or Flyway `outOfOrder`. The integration phase owns the compose volume: create a fresh one, do not prune.
- **Startup time**: the compose healthcheck `start_period` is 15m for the first seed. Keep the seed set-based (posting
  worker batches of 200).
- **e2e selectors**: the tour's `SELECTORS` still marks the intake, mapper, workbench, exports, cockpit and proof ids
  as PLANNED. Reconcile them with each `web/src/features/*/TESTIDS.md` before the first run. SSE event names: intake sends
  `ingestion.file` on topic `ingestion` (intake D33). The web pages, the intake test and the tour listened for `file`
  and were fixed in this pass. Banking sends `auto-match.progress` on `matching`.
- **proof.json**: `web/public/proof/proof.json` is a placeholder (`stamp.generated=false`). The proof artifacts script
  must run after the full verify and spikes, before the web image is built.

## 6. Integration phase: seed lane (2026-12-16)

- `app.mizan.seed` (`SeedBuilder`, `SeedQueue`, `SeedWorld`, `SeedStoreOrderSource`, `SeedIds`) and V90
  (`seed.template_build`) build the SEED tenant on the api's first start through the real services, check it (no DEAD
  job, every event POSTED, invariants zero) and freeze it; readiness stays DOWN until then. Design, build order and the
  measured story: `docs/spec/seed.md`.
- Fix in banking (V61): the deferred match-group checks are SECURITY DEFINER, otherwise every clone of a seed with
  match groups failed at commit as `mizan_cloner` ("permission denied for schema banking"). banking.md D28.
- `MizanApplicationIT` sets `app.seed.build-on-startup=false` (its context has the job runner on and shares the test
  container).
- Spike b: `SpikeBSeedCloneIT` (`@Tag("spike")`), artifact `spike-b-seed-clone.json`.
- Open for the integrator: the DNR trio of tour step 10 needs `disputes.detect` after the go-live posts (seed.md 7).

## 7. Integration phase: R1 tour lane (2026-12-16)

The R1 tour (`e2e/tours/r1-cod-order-to-cash.spec.ts`) is green through `scripts/demo-gate.sh` from a clean state
(stack ready in about 1m45s, tour about 35 s). Fixes, each at its root:

- **Web build in Docker (TypeScript 7).** `web/node_modules/.bin/tsc` pointed at the `typescript-5` alias (both
  packages declare a `tsc` bin), so every local `tsc` ran 5.9 with strict off, while the image's `npm ci` linked
  TypeScript 7, whose default is strict: 157 errors and no web image. `tsconfig.app.json` now sets `"strict": false`
  explicitly (the semantics the code was written and checked against), and `npm run build` / `npm run typecheck` call
  `node node_modules/typescript/bin/tsc -b`, so local runs and the image use the same compiler. Turning strict on
  (about 157 sites, mostly the generated schemas' optional members) is an open follow-up.
- **DNR trio (step 10).** disputes.md D-TOUR-1: the raise-exceptions handler wakes `disputes.detect` for the business
  date after raising something new on a go-live-POSTED entity. Running the detectors at the go-live itself was tried
  and rejected: it flags all 119 Swift October parcels before step 5 remits them.
- **Accessibility (axe on cockpit, workbench, mapper, approvals: zero serious or critical).** Sidebar group labels
  `text-sidebar-foreground/85` (3.86:1 before); the brand link, the command-palette button and the persona switcher
  had an `aria-label` that did not contain their visible text (label-content-name-mismatch): the brand link and the
  switcher now carry an `sr-only` prefix instead, the palette button is named by its own text.
- **Tour alignment** with the screens and the platform: every `SELECTORS` group is confirmed against the TESTIDS.md
  files; the mapper's verdict chip reads `PASSED` (intake TESTIDS.md) while the API outcome is `VERIFIED`; a
  self-approval is 409 `segregation_of_duties` with `rule` `maker_cannot_decide` (platform.md); `Problem` in
  `e2e/support/contracts.ts` is mirrored (the OpenAPI document has no `ProblemDetail`).
- **Persona switch helper** (`e2e/support/session.ts`): a 403 `csrf_invalid` answer to the demo login is skipped,
  because the CSRF cookie is shared with the tour's own API calls and the web client retries once with the refreshed
  cookie; the retry's answer is asserted (seen once).
- **Proof**: `SpikeBSeedCloneIT` writes `measured` (clone seconds), `unit`, `target` and `pass`, the fields
  `scripts/lib/proof-artifacts.mjs` reads; `proof.test.tsx` accepts the placeholder or a stamped `proof.json`,
  since the gate's order bakes the stamped file into the web image.
- **Banking claim-next race** (banking.md D29): a full verify caught `ConcurrencyIT.parallelClaimsLeaseEachProposalToExactlyOneChecker`
  failing once (one checker leased two proposals); `claimNext` now serializes per entity and checker.
- **Test fixtures exhausted ephemeral ports** (`ReportingIT` "BindException: Address already in use: getsockopt",
  seen by the seed lane and again here): `TestcontainersConfiguration.ownerDataSource()` and `clonerJdbc()` were
  `DriverManagerDataSource`s, one TCP connection per statement; they are now small Hikari pools.
- The merge of the seed and concurrency lanes was green before these changes: 469 unit tests and 464 ITs
  (`backend/target/tour-verify.log`), nothing disabled. The DoD run's results are in `docs/gate/r1-gate.log` and the
  stamped `web/public/proof/proof.json`.
- **Tour race fixed**: after "Activate" the Nile file is still NEEDS_MAPPING until the resume job runs; the tour's
  `waitForImportFile` now waits that stop out instead of failing on it (seen once in 8 gates).
- **Proof script**: `scripts/lib/proof-artifacts.mjs` reads spikes a, c and d from the fields their tests write
  (`postingsPerSecond`/`meetsTarget`, `oracleOutcome`/`rowErrors`, `maxMs`/brute-force agreement) when the generic
  `measured`/`pass` fields are absent.

### R1 gate (definition of done, PORTFOLIO 5.6), 2026-12-16

- Backend `./mvnw -B verify`: 469 unit and 464 IT, green; `rls-coverage.json` 80 covered, 2 documented exceptions, 0
  uncovered; `invariants-seed.json` 10 checks, 0 violations; `schema-inventory.json` written.
- Spikes (`scripts/spikes.sh`): a 1,368 postings/s against 5,000 (MISS, measured while the other projects built; 9.6k/s
  on a quiet machine, section 4); b clone 2.08 s (PASS); c VERIFIED (PASS); d max 13 ms, 400/400 brute-force agreement
  (PASS).
- Web: vitest 268/268, `npm run build` (TypeScript 7), oxlint 0 errors.
- OpenAPI: `openapi.json` and `schema.d.ts` regenerated twice, byte-identical (`cmp`).
- Restore drill on the running stack: 6 tenants, 60 invariant rows, 0 violations.
- Gate: green on 3 consecutive clean runs after the last fix; the last run (with the stamped proof.json baked into the
  web image, 12/12 Playwright tests) is `docs/gate/r1-gate.log` (`.gitignore` keeps `docs/gate/*.log`).
- Not done in this lane: release screenshots and the README release section (PORTFOLIO 5.6).

## 8. Integration phase: fixer lane (2026-12-16)

Every CONFIRMED finding of the tour lane's review was real and is fixed at its root, each with a test that fails
without the fix. Decisions are recorded in the module specs (references below).

| Finding | Fix | Test | Spec |
|---|---|---|---|
| M1 explicit recovery allocations could add up to less than the amount | the sum must equal the amount (422 `amount_mismatch`) | `DisputesFlowIT` (TRX-U) | disputes.md decision 26 |
| M2 a COD write-off of a DNR the courier remitted meanwhile FAILED the event (crossing) | write-off capped at the open `SHIPMENT:` item; OPEN DNR with a cleared item is dismissed at expiry; approval with nothing left reverts; rule overflow to SUSPENSE | `DisputesFlowIT.anExpiredDnrWhoseCashAtCourierItemIsClearedIsDismissedNotWrittenOff`, `PostingWorkerIT`, `EgRulesetsTest` | disputes.md 31, ledger.md rule table |
| M3 a statement processed before the parcel's delivery event credited an absent item (COD to OVERPAY, SHIPMENT never closed) | `PROCESS_STATEMENT` waits (30 s rechecks, 2 h budget) for submitted delivery events of final COD parcels | `ProcessStatementIT.aRemittedParcelWhoseDeliveryEventIsStillDueMakesTheStatementWait` | settlement.md D25 |
| M4 exceptions stored the raw AWB, so write-offs and recoveries missed the `SHIPMENT:` item | detectors use `awb_normalized`; insert applies `commerce.fn_normalize_awb` | `DisputesFlowIT.anExceptionStoresTheNormalizedAwbOfItsLedgerKey` | disputes.md 32 |
| M5 fee VAT corrections credited the correction's month, not the corrected invoice's | `ClaimRecovered.Allocation.feeDate`, `StatementRevised.feeInvoiceDate` (first issue of the chain) in the FEEINV keys | `EgRulesetsTest.feeVatCorrectionsCreditTheMonthOfTheFeeInvoiceTheyCorrect` | disputes.md 33, settlement.md D26 |
| M6 a mid-month cut-over overlapped OPENING and the first month | V160 check: cut-over on the 1st, opening end the day before | `LedgerContractIT.aCutOverStartsAMonthAndTheOpeningPeriodEndsTheDayBefore` | platform.md 31 |
| M7 BOOKS-mode OPENING exports did not balance | `GoLiveApproved` excluded from exports in every mode | `ReportingIT.aBooksModeExportOfTheOpeningPeriodLeavesTheOpeningJournalOutAndBalances` | reporting.md R-9 |
| SEC-1 permissions flattened over all entities of the scope | per-entity `eperms` and `dent` claims; authorities and `SessionUser.permissions()` follow the request's entity | `WebSecurityIT.permissionsApplyOnlyInTheEntitiesTheirGrantsCover`, `SessionTokensTest` | platform.md 25 |
| SEC-2 unsigned requests used up a connector's rate limit | connector limit spent after the signature verified; per-address failure limit | `WebhooksControllerTest` | platform.md 26 |
| SEC-3 webhook bodies read whole before the size check (26 MB at nginx) | `WebhookBodyLimitFilter` (declared length, bounded read); nginx `location /api/webhooks/` 1 MB | `WebhookBodyLimitFilterTest`, `WebhookIT` | platform.md 26 |
| SEC-4 reset deleted the old sandbox on the request thread | retired only; the pool worker deletes it | `DemoSessionIT` (reset) | platform.md 27 |
| SEC-5 sessions kept grants that ended (or missed ones that started) as the demo clock moved | clock advance revokes sessions of users whose grant validity changes | `BusinessClockIT.advancingPastTheStartOrEndOfAGrantRevokesItsUsersSessions` | platform.md 28 |
| SEC-6 audit CSV formula prefix missed leading spaces and newlines | `csvCell` matches `^ *[=+\-@\t\r\n]` like `CsvSafe` | `web/src/features/audit/audit.test.tsx` | (web) |
| SEC-7 webhook inbox showed customer PII | `WebhookPayloadMasking` on the inbox answers; stored payload unchanged | `WebhookPayloadMaskingTest` | platform.md 29 |
| SEC-8 one client could evict others' sandboxes through the cap | at most 4 live sandboxes per client; the cap spares sandboxes active within 15 min | `DemoSessionIT.oneClientHoldsAtMostFourLiveSandboxes`, `SandboxReaperIT.theCapSparesSandboxesInUse` | platform.md 30 |

- Test fixtures: `SettlementDb.shipment` now submits the projected delivery event (`deliveryEvent`), as commerce does
  before a statement arrives; `EgEventPayloads` FEE allocations carry a `feeDate`; `PostingWorkerIT` expects the
  over-large COD write-off to post (overflow) instead of failing.
- OpenAPI unchanged (`npm run gen:api` gives a byte-identical `schema.d.ts`): the new fields are event payloads and
  token claims, not API shapes.
- Not addressed: `amount_cap_minor` per entity (SEC-1 scope note); COD exceptions without an AWB keep the residual
  write-off (their key is not a shipment); the per-client sandbox list and the webhook failure limiter are in memory
  per instance, like the existing rate limits.
- Results: backend `./mvnw -B verify` 478 unit and 473 IT green (`backend/target/fix-verify.log`); web vitest 268/268,
  `npm run build`, oxlint 0 errors; demo gate PASS, Playwright edge 12/12 (`backend/target/fix-gate.log`).

## 9. Release docs (16 December 2026)

- Counts from the code: 51 tables (33 business, 18 platform, 0 AI; `schema-inventory.json`) and 33 views; 102 REST
  operations under `/api` plus 2 SSE streams (`/api/events`, `/api/meta/sse-check`) from the OpenAPI document; 33 routed
  screens (28 shell, 3 public, 2 print; portal placeholder and `/dev/skeleton` not counted). Written into SPEC 14 and the
  README. The table above SPEC's 50 is `public.platform_portal_table`.
- Decision: release screenshots come from the R1 tour itself. `MIZAN_SCREENSHOTS=<folder>` makes
  `e2e/tours/r1-cod-order-to-cash.spec.ts` save 1440x900 PNGs after each step's assertions passed; unset, nothing
  changes. The final gate ran with it pointing at `docs/screenshots/`, so the images and `docs/gate/r1-gate.log` come
  from the same clean run.
- Final artifacts: spikes a 1,442 postings/s (MISS), b clone 1.43 s, c VERIFIED, d max 14 ms with 400/400 agreement;
  proof-artifacts 0 of 11 inputs missing (backend unit 480/480, integration 475/475, vitest 268/268); gate PASS 12/12,
  stack ready in 1m43s, total 2m55s. The 60-second GIF is not recorded (README placeholder kept).

## 10. R3 merge and gate (24 December 2026)

Defects found by the merged gate and fixed at their cause:

| Finding | Fix | Test |
|---|---|---|
| `GET /api/meta/ai` never showed the tenant members to a browser: public endpoints do not read the session cookie (the AI lane's test injected the session) | `SessionCookieTokenResolver.OPTIONAL_SESSION`: this one public endpoint uses a valid back-office cookie; a forged, revoked or portal cookie reads the public body | `AiGatewayIT.theStatusReadsTheSessionCookie` |
| A generated XLSX had other bytes in the Linux container than on Windows (XMLBeans ends the XML declaration with the platform's line separator), so no fixture key and no hosted-allowlist hash matched | `DeterministicZip` always writes CRLF there. Every committed hash, fixture and held-out lock stays as frozen | `DeterministicZipTest` |
| The authored match fixture was keyed on statement dates the product does not have: Nile's files print none, so intake uses the period's end | `TourWorld` (test world) opens those items on the period's end; the hero fixture was rewritten for the new request (`54d3fcc3512d6b53`), its hand-written answer unchanged | `MatchSuggestFixturesTest`, `MatchSuggestionMockIT` |
| The workbench crashed on a suggestion: the handwritten web type had other field names than the API | The types derive from the generated schema (banking and intake) | `ai-suggestions.test.tsx`, the tour |
| The CSRF token was replaced on every authenticated request, so a write racing a background GET answered 403 (the "seen once" of the persona switch helper above) | `NullAuthenticatedSessionStrategy` for CSRF: the token stays for the browser session | `WebSecurityIT.authenticatedReadsKeepTheXsrfToken` |
| `/app/ai` with AI off showed its own empty state instead of the not-found page | `NotFoundPage` | R3 `@off` tour |
| Preview table of the mapper: scrollable region without keyboard access (axe, serious) | focusable, labelled region | R3 `@mock` tour |

Decisions: the default mode stays `off` (ADR-014); `eval-live` and `eval-detectors` are excluded from normal builds in the
pom; the detector labels stay frozen, so DELIVERED_NOT_REMITTED shows 15/44 precision (r3-gen-notes.md); the forecast
accuracy of the demo seed is published as measured, weak as it is; `SqlViewContractIT` now counts the `ai` schema.
