# R2 contracts phase: notes (r2-integration 10.1, phase C)

Written by the contracts integrator. Everything here is the frozen surface the R2 lanes build on. Lanes may add
members, columns and endpoints; they do not rename or remove what is listed. A lane that needs a change to another
lane's contract asks the integrator.

## 1. What exists after phase C

### Migrations (fresh databases only, `outOfOrder=false`)

| Version | Lane | Content |
|---|---|---|
| V9_3 platform_r2a_portal | PLAT | portal columns (`party_id` on approval_request, approval_decision, document; `user_id` on idempotency_key), party sync trigger, `platform_portal_party_ids`, 4-arg `platform_enable_portal_fence`, `platform_enable_portal_reference`, `platform_enable_rls` now adds `portal_deny`; `approval_request.category`, `approval_decision.evidence`; views `public.v_approval_request`, `public.v_approval_decision` |
| V19_3 / V19_5 / V19_7 ledger | LED | portal fences on posting/open_item, `fn_party_statement`; `journal.entity_seq`, `posting.tax_role/tax_key`, `account.report_line/revalue`, re-created `v_account`, `v_fiscal_period`, `v_journal`, new `v_tax_posting`, `fn_period_movements`, `fn_fx_exposure`, `fn_assert_period_accepts` (MZ001), `fn_entity_seq_high_water`; `fn_open_items_as_of` |
| V24_5 postingrules | LED | simulation and proposal columns, `posting_ruleset_guard` (MZ008, MZ023), re-created `v_posting_ruleset` |
| V39_3 / V39_5 / V39_7 commerce | COM | `customer_refund` (+ guard MZ010, view, clone 3950); `fn_sku_costs_at`; sales_order payment columns and guard (MZ008/MZ032), LANDED product costs (MZ030, MZ008), `v_order_attribute`, `v_payment_transaction`, `v_product_cost_history`, `v_issued_document_ref`, `fn_unit_cost` |
| V49_3 / V49_5 intake | INT | COMPUTED oracle, `v_statement` + totals; CAMT053 format |
| V59_3 / V59_7 settlement | SET | contract kinds, `v_contract_terms` + settle-to account; settlement_line R2c columns, `v_contract_schedule` |
| V69_3 banking | BNK | money_account R2a columns and checks, bank_line/bank_rule coding, re-created `v_money_account`, `v_bank_line`, new `v_cash_count` |
| V79_7 disputes | DSP | `recovery.posted_by` |
| V89_3 / V89_5 reporting | REP | scorecard, leakage, tie-out views and functions; `fn_statement_amounts`; `v_report_line_account` |
| V100-V103 payables | PAY | schema, `payment_run`, `bill`, `bill_line`, `payment` with every constraint of r2a 2.4, guards (MZ004, MZ008-MZ012), views (`v_bill`, `v_bill_line`, `v_payment`, `v_payment_allocation`, `v_payment_run`, `v_ap_open`, `v_cash_expectation`), clones 10000-10030 |
| V120-V128 tax | TAX | `e_invoice_document` (+ R2c columns, immutable trigger, view, clone 12000), WITHHOLDING kind, `vat_return` (MZ021, MZ022, clone 12100), box functions, `fn_return_postings`, `v_vat_return`, `tax.v_cash_expectation`, KSA evidence indexes, trigger and `v_e_invoice_evidence` |
| V130-V131 close | CLOSE | `close_task` (MZ001, MZ024), `recurring_journal` (MZ008, one ACTIVE per code), `fn_lines_balanced`, views, clones 13000/13010 |
| V140 treasury | TRE | `forecast_run` (MZ031, MZ008), `fn_forecast_weeks`, `v_forecast_run`, `v_lag_sample`, clone 14000 |
| V150 profit | PROF | `order_margin`, `v_order_margin`, clone 15000 |
| V160_3, V161, V164, V168 platform | PLAT | auth columns + `platform_find_login`/`platform_record_login`, RETURNED approvals, delegation, document and connector kinds; `party_bank_account` (+ guard, fence, view, clone 195); scenario, promote-to-seed, audit hash chain, daily flash subscriptions; connector kind pattern |
| V162, V165, V169 | PLAT | placeholders (`select 1`): seed rows come from the PLAT lane |

### Java

- Permissions, roles (EMPLOYEE, SUPPLIER, `Role.BACKOFFICE`), `Permission.R2`, approval subject types, SQLSTATE and
  constraint mappings in `SqlStateProblems` (MZ010-012, MZ021-024, MZ030-032 and every named constraint of r2a 2.10,
  r2b 2.6, r2c 6.5).
- Modules `payables`, `close`, `treasury`, `profitability` (`@ApplicationModule` with the allowed dependencies of
  r2-integration); `tax` may now use `ledger`.
- Event and job payload records in each producer's API package (payables, commerce, banking, tax, ledger, close,
  settlement, postingrules, reporting, treasury, profitability, disputes, platform.approvals, platform.party). Pre-existing
  `tax.FeeInvoiceEvidenced` and `tax.VatReturnLocked` were kept as they were.
- Typed controllers for every endpoint of r2-integration 7.1 (bodies `throw Problems.notImplemented()` = 501
  `not_implemented`), with DTOs:
  `platform.auth.CredentialsController`, `platform.payees.PayeesController`, `ledger.web.ManualJournalController`,
  `postingrules.web.RulesetEditorController`, `commerce.web.RefundsController`,
  `banking.web.MoneyAccountCommandsController`, `payables.web.{Bills,PaymentRuns,Payments}Controller`,
  `payables.portal.PortalController`, `tax.web.{EInvoices,VatReturns}Controller`, `treasury.web.TreasuryController`,
  `profitability.web.ProfitabilityController`, `close.web.CloseController`, `reporting.web.R2ReportsController`.
  The lane replaces the body and may move the method into its own controller class, keeping path, method and
  permission. DTO members are the r2a/b/c field lists, trimmed to what the screens need; JSON-shaped sub-objects are
  `JsonNode` until the lane types them.
- `JdbcLedgerSetup.installChart` writes `report_line` and `revalue`; `ledger/chart-eg.json` (101 accounts) and
  `ledger/chart-ksa.json` (99) carry every R2 account of r2-integration 5.

### Web

Empty feature folders with `routes.tsx` (no routes, no nav) and `messages.ts` (one `title` key), registered in
`app/features.ts` and `i18n/catalog.ts`: payables, portal, refunds, scorecards, tax, close, statements, treasury,
profitability. `src/api/openapi.json` and `schema.d.ts` are regenerated from the stub controllers.

### Tests touched

RolesTest (EMPLOYEE, SUPPLIER, R2 rows), SqlContractTest (owners payables, tax, close, treasury, profit; ranges 100-159;
the `tax` Java package and V120-V129 now belong to owner `tax`, which owns schema `tax`; ledger still owns `tax` too),
BankingContractIT (two R2a endpoints, 3 policies), TenantCloneIT (platform step 195), PrincipalIsolationIT (FENCE mode only),
SettlementContractIT (3 policies, R2c views), CommerceContractIT (R2 table and views, clone 3950), IntakeContractIT
(`v_statement` totals columns), LedgerContractIT (R2 tax tables and clone steps >= 10000 left to TAX), DemoSessionIT
(owner gains the R2 read permissions and bankaccounts:approve), TaxAndRulesetInstallersIT (101 accounts).
Java enums gained `OracleMethod.COMPUTED` and `FileFormat.CAMT053` (RawFiles refuses camt.053 until INT adds the parser).

## 2. Deviations

- D-P1: R1 already has `V160__platform_cut_over_month_start.sql`, so the R2a platform auth migration is `V160_3`.
- D-P2: `approval_request.category`, `approval_decision.evidence` and the views `public.v_approval_request` /
  `v_approval_decision` live in V9_3 (not V160_3): module migrations V101 and V130 read them before V160 runs.
- D-C3: `sales_order_payment_instrument_check2` only requires COD orders to have no instrument; r2c's strict
  equality would reject R1's PREPAID orders, which have no instrument.
- D-T1: V125 carries only the `order_reference` index; V128 has no fallback block (the e-invoice table already has
  the R2c columns from V120).
- D-T2: tax code rows (WHT, KSA, out of scope) are not inserted by migration: the TAX lane adds them to the resource
  `tax/eg-tax-codes.json` (and a KSA file), loaded at entity setup (gap G-T1).
- D-P3: `platform_enable_portal_fence` has a fifth argument `open_to_unset` (default false). The platform tables R1
  reads before a principal kind is set (party, app_user, document, idempotency_key, audit_event, approval_request,
  approval_decision, party_bank_account) use true: a session without a principal kind passes like staff, portal sessions
  are fenced. Module tables keep R1's rule (no principal kind sees nothing).
- D-P4: every tenant table now has three policies (tenant_isolation, entity_scope, portal_deny or portal_fence);
  BankingContractIT and SettlementContractIT count 3; PrincipalIsolationIT checks the fence for mode FENCE only
  (REFERENCE tables carry portal_ref_* policies).
- D-W1: `POST /api/e-invoices` is two handler methods (JSON `{action: SYNC}` and multipart upload), separated by
  `consumes`.

## 3. Contract stubs the owning lane must fill (signature and columns are frozen)

| Object | Lane |
|---|---|
| `commerce.fn_goods_in_transit` (returns no rows) | COM |
| `settlement.v_order_charge`, `settlement.fn_estimate_fees` | SET |
| `reporting.v_courier_scorecard`, `v_leakage`, `v_courier_balance_tieout`, `fn_courier_balance_tieout_lines`, `fn_statement_amounts` | REP |
| `tax.fn_fee_invoice_tieout`, `fn_output_coverage`, `fn_vat_vs_authority` | TAX |
| `treasury.v_lag_sample` (partial) | TRE |
| `payables.v_cash_expectation`: payroll rows and the WHT deduction | PAY |
| all 52 R2 endpoints (501 until implemented) | per controller above |

## 4. Known gaps and lane TODOs

- R1 clone functions do not yet copy the new R2 columns of `commerce.sales_order`, `commerce.product_cost`,
  `settlement.settlement_line`, `disputes.recovery`, `banking.bank_line`, `banking.bank_rule`: the owning lane
  re-creates its clone function in its own migration range (same name, same registry row).
- `ledger.fn_number_journals` must set `journal.entity_seq`; `fn_invariant_report` gains the R2 checks (LED).
- Seed rows of V162 (EMPLOYEE/SUPPLIER users, portal grants), V165 and V169 (R2b/R2c seed) come from PLAT and SEED.
- Payload records for R2c settlement events (`WalletStatementVerified`, `PayoutVerified`,
  `MarketplaceStatementVerified`) are not written: SET writes them from r2c 4.1.
- The R1 column lists of re-created views (`v_account`, `v_fiscal_period`, `v_journal`, `v_posting_ruleset`,
  `v_contract_terms`, `v_money_account`, `v_bank_line`) are guarded by Postgres itself: `create or replace view`
  refuses a changed prefix, so the migrations applying is the proof.

## WEB-D (shell) decisions and hand-offs (R2)

- `defineFeature` has `portalRoutes` (paths relative to `/portal`, rendered in `PortalShell` under
  `RequireAuth app="portal"`) and `portalNav` (`PortalNavEntry {id, order, label, to, icon, permission?, end?}`; header
  links on md+, bottom bar on phones). The PAY lane provides the `/portal` index route (home); until then `/portal`
  shows `portal-not-found` inside the shell. `/m/*` redirects to `/portal`.
- Nav sections: `payables` (after `banking`) and `close` "Close and tax" (between `ledger` and `reports`).
  `src/app/permissions.ts` lists every R2 permission of `Permission.java`.
- `@/app/portal` exports `portalMeQuery` / `usePortalMe()` (key `['portal','me']`); portal pages reuse it.
- Step-up: `@/lib/api` exports `useStepUp()` / `withStepUp(command)`, `isStepUpRequired`, `postStepUp(code)`.
  Wrap the command closure (it keeps its own `Idempotency-Key` and `If-Match`): `stepUp(() => api.post(url, body,
  { idempotencyKey }))`. Kit: `StepUpDialog`, `StepUpHost` (mounted by both shells), `DemoAuthenticatorPanel`.
  P1 body uses the generated `CredentialsRequest` field `totpCode` (r2a says `code`).
- Entity switcher (c G9): `@/app/entity` `sessionEntities(me)`, `syncEntitySelection`, `selectEntity`; choice stored in
  sessionStorage `mizan.entity` as `{tenantId, entityId}` (dropped on another sandbox or out-of-scope entity),
  applied in AppShell render before page queries run, then `invalidateQueries()`.
- Scenario picker: shared `ScenarioPicker` (`components/shell`) on the landing (links) and the persona picker
  (toggles); `usePersonaLogin` / `authApi.demoLogin(persona, scenario)` send `scenario` only when chosen.
- No portal language switch: the R1 UI catalog is English only (Arabic exists for print views); recorded as a gap.
- The shell's old `portal.*` message namespace was renamed `portalShell.*` so the portal feature owns `portal.*`.
- Needs from backend lanes: `DemoLoginRequest` gains `scenario` (`going-live` default, `month-end`), and a demo-login
  with a scenario other than the current sandbox's clones a fresh sandbox; `MeResponse` gains `demoAuthenticator`
  (demo mode); `PersonaView.available` true for the four portal personas (PLAT).

## Merge integration (R2 wave, integrator)

### What the integrator changed

- Merged tree compiles; `CommerceR2IT` moved to the 18-argument `ApprovalRequestView`.
- `payables` passes `SqlContractTest`: no `now()` in Java SQL (`PaySupport.now()` passes the app clock), the run proposal
  reads `banking.v_money_account`.
- PAY's reflective seam is gone: `payables.internal.DirectPlatformSeams` binds `PlatformSeams` to `StepUp.require()`,
  `BalanceGuards.move("CASHBOX:{code}")` (banking's `CashBoxBalances` provider), `PayeeBankAccounts.find/active`
  (decrypted IBAN only for the ACTIVE account), `PayeeBankAccounts.propose(..., "PORTAL", letter)` (letter stored as a
  party-fenced document) and the new commerce API `commerce.RefundPayees` (impl `commerce.refunds.JdbcRefundPayees`,
  PiiCipher fields `refund_payee_name` / `refund_payee_account`). Release now really needs step-up (403
  `step_up_required`); refunds and IBANs without an ACTIVE row answer 409 `bank_account_not_active`.
- Tests: `payables.PayablesFixture` (Books sandbox, supplier, superseding the V162 BILL/PAYMENT_RUN policies with a
  one-level version), `PayablesFlowIT` (release refused without step-up, then released stepped up),
  `ConcurrencyIT` R2 exit cases (parallel APPROVE/REJECT on one level: one 200, one decision row; eight parallel
  releases of one run: one 200, payment SENT once, one `PaymentReleased`), `PrincipalIsolationIT
  .aSupplierCannotReadAnotherSuppliersBills` (party RLS on `payables.bill` / `bill_line`, no cross-party update).
- Web: `schema.d.ts` regenerated from the merged `openapi.json`; `intake` `Party` = `PartyDetail`; mapper
  `FIELD_SPECS` lists the 32 R2 canonical fields with no R1 kind (the mapper still binds R1 kinds only);
  statements' `FinancialStatement` omits the generated R2 members it re-declares; `src/test/personas.ts` mirrors
  `Role.java` (R2 permissions, portal personas); nav and close tests follow.
- e2e: `tests/platform.spec.ts` portal case is the R2 behaviour (portal persona available, `portal-shell` at /portal
  and /m); `tests/tour-steps.spec.ts` checks the R2a/R2b/R2c step titles against PRODUCT 11 (green).
- Lane-need checks that needed no change: every R2 business event type has an EG-SYSTEM rule; every statement kind
  but BALANCE_REPORT routes to a consumer job and every routed job type has a handler; `ConnectorKind` has ETA_MOCK,
  SALLA_MOCK; V162/V165/V169 seed the approval policies the lanes asked for (CASH_VARIANCE, REFUND, close 302-304).

### Decisions (integrator)

- D-I1 Argon2id stays out: no new dependency in R2; PBKDF2 (D-PL2) is kept, hashes carry a format prefix.
- D-I2 Report-line catalog stays at classpath `reporting/lines/EG-v1.json` (REP R-D1); SPEC 14 deviation.
- D-I3 KSA e-invoices sit in nav section `payables` next to e-invoices (TAX), not `close`.
- D-I4 Local R2 type extensions in `features/*/api.ts` (tax, statements, scorecards, exports, profitability,
  treasury) are kept: they compile against the regenerated schema; removing them is cleanup, not R2 scope.

### Hand-over to the seed and tour agent

Seed builder (R2aSeedSteps, R2b going-live part, R2cSeedSteps, then clone and R2bSeedSteps; r2-integration 8.1):
- EG01 to BOOKS through `PUT /api/entities/{id}/settings {mode}` (D-PL5); dated actions under `SeedClock.at(date, ...)`.
- Vendor and employee IBANs (r2a 9.1) through `PayeeBankAccounts.importOpening`; Hany's pending PCB change (last 4
  `0562`) left for the tour.
- Money accounts (cash boxes with custodian, cards settled from a bank, bank `iban/bic/file_format/
  first_cheque_number`) through `banking.MoneyAccounts.upsert`; R2 provider contracts need terms in the contract
  currency and no rateCard.
- `ledger.ChartOfAccounts.install(SA01, "KSA")`, `ledger.FxRates.record` (FX_MOCK SPOT 13.0425 for the group tile).
- ETA mock documents `seed/r2*/eta-*.json` and the ETA_MOCK connector config `{entityId, taxpayerId}` (row in V162).
- A `system` persona user per tenant (store-webhook refunds use it as `requested_by`); intake template count is 13.
- Backtests: `treasury.ForecastRuns.queueBacktest(entity, sunday)` for r2c 9.3 step 7 Sundays and
  `queueSnapshot(entity, 2026-12-02)`, then drain `treasury.run-forecast` and `treasury.evaluate-accuracy`.
- `profitability.rebuild` with `RebuildMargins(entity, 2026-09-01, 2026-12-02)` per entity after loading.
- `month-end`: clone of going-live driven to 2026-12-07, `tenant.scenario = 'month-end'`, promoted with
  `platform_promote_to_seed`; `SandboxPool.claimScenario` answers 404 `unknown_scenario` until it exists.
- Labels: `labels-r2a.json` (`tour.refund.orderNumber`, `tour.balanceTieout.NILE.differenceMinor`,
  `tour.bankChange.iban`), `labels-r2b.json` (`tour.inventoryTrueUp.varianceMinor`), all served by
  `GET /api/demo/files/{name}`.
- Keep r2-integration 8.2 (R1 tour): no PROPOSED match group on EG01 PCB/DTB, R2 pending approvals use R2 subject types.
- Unit tests and ITs that assume one entity, a fixed persona count, or create `FX-FEED` / `ALEX-GLASS` / version-1
  policies must allow for V162/V169 (see `PayablesFixture`).

Tours (none run yet): reconcile every `// LANE` id in the tours' `S` objects with the features' `TESTIDS.md`, and the
JSON member names with the regenerated `schema.d.ts`. Step-up posts `CredentialsRequest.totpCode`. Known gaps the
tours will hit, by lane:
- PAY web: bill detail/entry, refunds UI, cash-count UI, portal claim, supplier bill, bank-change, statement and
  payments pages (backend endpoints exist); MANAGER_APPROVED / RETURNED_FOR_INFO bill states not driven; early-payment
  discounts not applied.
- PLAT web: vendor bank-account screens, approvals RETURN / VERIFY evidence entry, delegation and invitation forms,
  R2 settings forms, audit chain badge. Portal session TTL equals back-office.
- OPS: card FX auto-match, marketplace fee and wallet payment-fee checks, chargeback write-off component; web forms
  for money accounts, cash boxes, coding drawer.
- COM: Salla processor (SALLA_MOCK now exists) and Salla wallet ingestion; CAMT053 built-in template needs a bank party.
- TAX: no `/print/vat-returns/:id`, no KSA document drawer; coverage resolve offers EXPLAINED/OTHER only.
- CLS: FX revaluation and inventory true-up never exercised on real data.

## Seed and tours (R2, seed agent)

### Decisions

- **D-S1 HTTP seed.** The R2 seed steps (`app.mizan.seed.R2aSeedSteps`) drive the story through the real HTTP API on
  the app's own port as the named personas (`SeedHttp`: a fresh session JWT per request from `SessionIssuer`, CSRF
  double submit, `Idempotency-Key`). History dates come from the header `X-Mizan-Seed-Date: <date> <token>`
  (`platform.time.SeedDateFilter`, a per-process random token, so only the seed itself can set it), applied through
  `SeedClock`. Job threads run on the tenant clock. `SeedTest` therefore runs with `RANDOM_PORT`.
- **D-S2 static R2 data.** The received ETA documents of r2a 9.4 are a hand-authored deterministic resource
  (`seed/r2a/eta-received.json`, uuids = name-based SHA-1); only R1-dependent items are computed at seed time (the
  refund's order, Nile's balance report, the DTB statement of 1-2 Dec with run 1's total).
- **D-S3 tax-authority bank accounts.** r2a 9.2 lists IBANs for SI-AUTH and ETA, but payee bank accounts are refused
  for non-supplier/employee parties (`invalid_party_kind`); the seed leaves them out (R2b pays authorities by run
  without them).
- **D-S4 credit note relation.** `payables.create-draft-bill` relates a credit note first to the invoice its own
  e-document references (`referenced_uuids`), then falls back to the latest invoice (DP-CN-2026-0042 -> 1102).
- **D-S5 header sizes.** The R2 session cookie (entity permissions of two entities) exceeds nginx's 8 KB default:
  `large_client_header_buffers 4 64k`, `proxy_buffer_size 64k`, Tomcat `max-http-request-header-size: 64KB`.
- **D-S6 ledger accounts 1140/2160.** No API creates ledger accounts; the seed inserts them like 1120/2130 (r2a 4.1).
- **D-S7 own riders manifest.** The manifest carries `net_handed_in` (= COD) so the oracle's row identity applies;
  prices 11 x 950.00 + 1,030.00 = 11,480.00.
- **D-S8 portal reads.** Portal team rows carry `approvalVersion` (portal roles cannot read approval requests);
  portal payments carry `runNumber`, `whtMinor`; a BANK_ACCOUNT request answers its `approvalRequestId`.
- **D-S9 cash counts.** `POST /api/import-files` also accepts `cash:manage` for kind CASH_COUNT (the treasurer counts
  the box, r2a 7.6).
- **D-S10 pre-coded drafts.** A bill line without an account takes the suggested account (REMEMBERED, then
  VENDOR_DEFAULT, then CATEGORY_DEFAULT) when the draft is written, so ETA drafts arrive coded (tour step 1 shows
  6410 and submits without editing); the suggestion source stays on the line.
- **D-S11 idempotency keys of portal users.** `IdempotencyStore.reserve` writes `user_id` (the requesting user):
  the `portal_fence` policy on `idempotency_key` refused every portal request carrying an `Idempotency-Key` (500).
- **D-S12 approval party and category.** Bills, claims and advances open their approval with the party and the
  bill category (`OpenApproval` 9-argument form): without the party the portal fence refused the claim's approval
  row, the LINE_MANAGER level had no manager, and category routing (PROFESSIONAL_SERVICES) never applied.
- **D-S13 document numbers under the portal fence.** `PaySupport.nextNumber` reads the entity-wide max with the
  transaction-local principal kind set to staff and restores it: a second employee's claim got a duplicate number.
- **D-S14 payroll in the seed.** The month-end scenario imports payroll-2026-11 (net 156,730.00) through the generic CSV
  template `seed/r2a/payroll-template.json`; the cash forecast needs it. Accounts the story adds (1140, 2160) copy a
  sibling's attributes through `LedgerSeedHooks.addAccountLike`.
- **D-S15 accruals wait for the fee job.** The ACCRUALS task is DONE only when no `settlement.accrue-expected-fees` job
  of the period is pending (`JobQueue.hasPending(type, dedupeKeyPrefix)`); posting the inventory true-up re-runs the checks.
- **D-S16 account 2410 is revalued** (`"revalue": true` in both charts, r2b's account table).
- **D-S17 forecast clones.** `clone_treasury_forecast_run` remaps the ids inside the run's JSON; the input hash stays the
  seed's, because it is the fingerprint of the original run.
- **D-S18 actual gateway fees.** `settlement.v_order_charge` gives the charged fee of every gateway line (it was null for
  captures, so PAYMENT_FEE stayed ESTIMATED). The view counts a statement from POSTED on, which comes after its events
  posted, so intake enqueues `profitability.statement-posted` at that move and the statement's orders are recomputed.
- **D-S19 demo-only beans.** The R2 seed steps are `@ConditionalOnDemoMode`; `platform.demo` is the named interface
  `platform-demo`. `SeedTest` sets its properties in a context initializer (it reached the default database before).
- **D-S20 tour helper.** `switchPersona` waits until the previous persona menu is unmounted before opening it again: a
  click during its exit animation is lost (a probe of 40 back-to-back switches lost 29, each with the old menu mounted).
- **D-S21 event streams.** Heartbeat 5 s (was 15) and 20 streams per user (was 10): the server notices a closed page
  only at a heartbeat, so quick navigation could answer 429 `too_many_streams`.

## RESUME NOTE for the seed and tour agent (2026-12-22)

**Closed.** All four tours run in the gate; result in docs/gate/r2-gate.log. The notes below are history.

An earlier seed-and-tour agent was cut off when the machine stopped. Its work is in the tree: the R2 seed builds (seed
package, V99_x), several module fixes, larger nginx proxy buffers, and a first gate run in which the R1 tour, the R2a
tour and the portal test of e2e/tests/platform.spec.ts failed (e2e/test-results/ and e2e/playwright-report/ hold the
traces). Do not start over: read `git`-less diffs through file times, check what exists, then continue from those failures.
- The review pass is done: r2-review-findings.md. Fix the blockers that touch a tour as you meet them (VAT lock journal,
  reverse charge in foreign currency); the fixer handles the rest after you.
- Save wall-clock time: iterate a failing tour against the running stack and rebuild only what changed; use the full
  clean-state gate for confirmation. Run independent suites (backend tests, web vitest, build, oxlint) at the same time,
  never two gates or two backend verifies of the same tree at once.

### Second resume point (2026-12-22 14:15, network drop)

The second seed-and-tour agent was cut off by a network failure, not by a defect. State it left, confirmed from its log:

- Fast loop in the session scratchpad (a temporary folder outside the repo): `dev.sh`
  (compile, newdb, q, run), `runm.sh` (month-end stage onto dev_m, port 8184), `runt.sh SPEC...` (fresh dev_t from
  `TPL`, port 8183, then the tours), `runt.out` / `tour_x.log` (last results). Copy the scripts' approach; do not rebuild it.
  `dev_m1` was the latest seeded template. The dev databases live in Mizan's own Postgres container.
- Just written, compiled and seeded, not yet covered by a test run: clone remapping of `KIND:{uuid}` keys
  (`ledger_clone_remap_key` in V12, V19_5, V60, V103), `include=costs` and `costSource` on GET products (needs the
  OpenAPI export and schema.d.ts regenerated), `refundOf` helper in the R2a tour.
- Last tour run, each tour stops at its first failure:
  - R2a step 9 (r2a-pay-and-spend.spec.ts:699): `scorecard-row-swift` matches two rows (periods 2026-11 and 2026-12).
  - R2b step 4 (r2b-tax-and-close.spec.ts:347): the ACCRUALS procedure leaves its task IN_PROGRESS instead of DONE.
  - R2c step 6 (r2c-cash-and-margin.spec.ts:330): forecast outflow categories lack PAYROLL.
- Month-end seed check `output_coverage` reported FAIL with 3 findings (DELIVERED_WITHOUT_DOCUMENT among them); find out
  whether those are the planted cases or a real gap before the close steps rely on it.
- Then the R1 tour, the platform.spec.ts portal test, the full clean-state gate, and the backend verify remain.
