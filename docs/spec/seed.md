# Seed builder: the SEED tenant "going live today" (`app.mizan.seed`, V90)

Builds SPEC 6.1-6.3 through the real services on the api's first start, freezes it, and lets the warm pool clone it.
The generator (`app.mizan.seed.generator`, docs/spec/generator.md) supplies every byte; this package only drives the
modules' public seed hooks and the job queue. Lane: seed (docs/spec/lanes.md section 3).

## 1. Classes

| Class | Role |
|---|---|
| `SeedBuilder` | `SeedTemplateBuilder` (platform SPI) and `ApplicationRunner`: builds, checks, freezes; `isReady()`, `invariants()`, `lastBuild()` |
| `SeedQueue` | waits until the SEED tenant's `work_item` rows are neither READY nor RUNNING; a DEAD job created since the build started fails the build |
| `SeedWorld` | `WorldGenerator.generate(GeneratorConfig.defaults())` and `WorldFiles.render`, once, lazily; the backfill records |
| `SeedStoreOrderSource` | commerce's `StoreOrderSource` SPI over `backfill-orders.jsonl`; answers for the SEED tenant's EG01 only (cursor = record index) |
| `SeedIds` | SEED tenant, EG01, connector codes, cut-over 2026-11-01, business date 2026-12-02 |
| V90 `seed.template_build` | one row per SEED tenant: `version`, `generator_seed`, `state` BUILDING/READY/FAILED, timings, `fingerprint` (content counts), `invariants` (the report at freeze), `last_error`; tenant RLS, not cloned |

## 2. When it runs

- Bean only when `app.seed.build-on-startup` (default true) and `app.jobs.enabled` (default true) and
  `app.auth.mode=demo`. Tests that do not want the story keep the runner off (every platform test annotation already
  sets `app.jobs.enabled=false`; `MizanApplicationIT` sets `app.seed.build-on-startup=false`).
- `ApplicationRunner` with the highest precedence: Spring Boot publishes readiness `ACCEPTING_TRAFFIC` only after the
  runners return, and the platform's `demoPool` indicator and the warm pool wait for `isReady()`. So
  `/actuator/health/readiness` is DOWN until the template is frozen, and no sandbox is cloned before that.
- Startup finds a READY row of the current `SeedBuilder.VERSION`: nothing is built. Otherwise (no row, BUILDING after a
  crash, FAILED, or an older version) it builds; every hook is idempotent (uploads dedupe by SHA-256, webhooks by
  provider event id, installers by code), so a rerun on a half-built tenant converges.
- Any failure throws from the runner: the application does not start (loud failure), and the row says FAILED with the
  error.

## 3. Build order (integration-notes.md section 3)

All calls run as the SEED tenant's SYSTEM principal with every entity in scope (`EntityScope.callWithAll`), one
transaction per hook; jobs run on the normal background job runner and the builder waits for the queue to drain.

1. `LedgerSetup.installEntity(EG01)`, `TaxSetup.installCountryPack("EG")`, `PostingRulesets.installSystemRulesets(EG01)`.
2. `SettlementSeedApi.installSeedContracts(EG01)` (the PROVIDER parties come from V5).
3. `IntakeSeedApi.installSeedTemplates(world::file)`: 10 ACTIVE templates verified on the generator's own files; Nile V2
   stays out (tour step 6).
4. Go-live: `IntakeApi.upload` of `opening-tb.csv` and the three `opening-items-*.csv`, each drained. Go-live becomes
   IMPORTED and stays there (tour step 2 ties out and approves it).
5. `BankingSeedApi.installSeed(EG01, 2026-11-01)` after OPENING_ITEMS is published (the BANK_BALANCE lines become the
   accounts' opening balances).
6. Commerce: `ProductCatalog.upsertProducts` (40 SKUs, tax code `EG-VAT-14`) and `recordCosts` (SEED, from 2026-01-01),
   `CommerceSeedHooks.backfillFromSources(EG01)` (pulls `SeedStoreOrderSource`: 176 reference-only orders), then
   `webhooks.jsonl` (4,275 deliveries) through `WebhookIntake.receive`, each signed by `Connectors.sign` exactly like an
   HTTP delivery. Decision: the stream is delivered in runs of consecutive deliveries of one connector, and each run
   drains before the next, so the two connectors' events apply in stream order (a courier event never overtakes the
   store event before it); the platform applies one delivery per connector at a time.
7. Settle (below), then the pre-tour statements in statement-date order: Nile 1-25 Nov (7) and ShipHub W1-W4 (4), each
   drained (intake -> `settlement.process-statement` -> posting), settle, then `dtb-statement-2026-11.mt940`
   (`banking.process-statement` -> `banking.auto-match`).
8. `CommerceSeedHooks.sweepShipments(EG01)`, settle.
9. `DisputesSeedApi.detect(2026-12-02)`, settle.
10. The tour's sample files (SPEC 6.3) as `SAMPLE` documents of EG01 (subject key `seed-sample:<name>`, metadata
    `description` and `tourStep`): `swift-statement-2026-10.csv` (5), `nile-statement-2026-11-26.xlsx` (6),
    `swift-statement-2026-10-rev2.csv` (7), `pcb-statement-2026-11.xlsx` (8), `swift-claim-response.csv` (11). They
    clone with the tenant and are listed by `GET /api/demo/files`.

"Settle" = drain the queue, `LedgerSeedHooks.postPendingNow()`, repeat until it posts nothing and the queue is empty.

## 4. Checks before the freeze (each failure fails the startup)

No DEAD job since the build started; every business event POSTED; every webhook PROCESSED or DUPLICATE; no REJECTED
import file; go-live IMPORTED; `ledger.fn_invariant_report()` for the SEED tenant all zero (a null counts as a
failure). Then the row becomes READY with the fingerprint and the report. "Frozen" means: the builder never writes
the tenant again, the business date never moves (only `platform_advance_business_days` would, and only sandboxes get
the demo clock), and the pool clones exactly this state.

## 5. What the seed holds (default world, measured by `SeedStoryIT`)

- Orders: 925 November (712 DELIVERED, 21 PARTIALLY_DELIVERED, 86 RETURNED, 28 CANCELLED, 78 OPEN, unfulfilled at
  month end), 176 reference-only (151 DELIVERED, 25 RETURNED). Shipments: 1,000 (FORWARD 819 + 176 reference-only,
  EXCHANGE 2, RETURN_PICKUP 2, CASH_COLLECTION 1); none in transit.
- Statements: OPENING_TB 1 and OPENING_ITEMS 3 (PUBLISHED), REMITTANCE 11 (Nile 7 POSTED, ShipHub W1-W3 BANKED, W4
  POSTED), BANK 1 (DTB, POSTED). Match groups: 3 APPROVED EXACT_REFERENCE (ShipHub W1-W3 on DTB).
- Business events: 765 journals from OrderDelivered 712, PartialDelivery 21, RefusalFeeCollected 11, ExchangeDelivered 2,
  ReturnPickupRefundPaidByCourier 2, CashCollected 1, RemittanceVerified 11, BankLineMatched 3, BankLineCategorized 2;
  4,844 postings, all numbered.
- Open items: 1200 SHIPMENT (November parcels not yet remitted), 1210 REMIT 8 (Nile's seven statements, paid into
  PCB and imported in tour step 8, and ShipHub W4, paid 1 Dec), 1150 XFER -150,000.00 (DTB's side of the 12 Nov own
  transfer; PCB's side arrives with step 8), 1410 FEEINV (input VAT pending evidence). No OVERPAY, SUSPENSE or
  provider-payable leftovers.
- Exceptions: exactly one, the planted expiring Nile FEE_OVERCHARGE `FEE_OVERCHARGE:NILE:NE-20261104:NE7204107783:DELIVERY`,
  exposure 17.10, OPEN, deadline 2026-12-03 (1 BD after the business date; it expires with "advance 10 business days").
  No exception on any legitimate variant of the pre-posted statements (exchanges, return pickups, cash collection).
- The Swift DNR trio (SW40319948, SW40319970, SW40320058; delivered 4, 5 and 7 Oct) are reference-only DELIVERED parcels,
  on the go-live pending-COD export and on no remittance statement. Their DELIVERED_NOT_REMITTED exceptions cannot
  exist in the seed: the detector reads the opening CASH_AT_COURIER items, which post only when the tour approves the
  go-live (see section 7).

## 6. Tests

- `SeedStoryIT` (`@SeedTest`: the whole application with the job runner on, the seed builder on, the pool and purge
  off, against its own Postgres container `SeedTestcontainers`, so the shared container of the other tests keeps its
  migrated SEED tenant; the context closes after each class, because `EntityScope` answers from the newest live
  context's entity loader and a lingering seed context would answer for the shared container's tenants). Asserts the story above against `labels.json` and the generator's world; writes
  `target/artifacts/invariants-seed.json` (each check id, description, violation count; date, java.version, os.name,
  processors) and `target/artifacts/seed-story.json` (status counts, open-item balances, exceptions, build row).
- `SpikeBSeedCloneIT` (`@Tag("spike")`, R1 day-1 spike b): the seed build time and one `platform_clone_tenant` of it,
  then its delete; writes `target/artifacts/spike-b-seed-clone.json` (target: clone <= 10 s; the numbers are reported
  as measured).

## 7. Open points for the integrator

- **DNR in tour step 10 (resolved by the tour lane, disputes.md D-TOUR-1).** `disputes.detect` was enqueued only by a clock advance (`disputesClockListener`). The tour
  approves the go-live in step 2 (the opening CASH_AT_COURIER items post) and expects the three DNR exceptions in step
  10, with no clock advance in between. Suggested smallest fix: when the go-live posts (ledger's `GoLiveFinisher`),
  enqueue the job type `disputes.detect` with payload `{"asOf": <business date>}` (a job between modules, SPEC 4.2), or
  let disputes' detect also run from a job the go-live posting enqueues. Not done here: it is outside the seed lane and
  the seed itself is correct.
- The planted overcharge's `trigger_date` is the event date (2026-11-05), so its deadline is 2026-12-03; the
  cross-lane decision asked for the statement date (deadline 2026-12-06). Both are 1-5 BD after 2 Dec and expire by 16
  Dec, so the tour holds either way.
- Compose: the api needs `MIZAN_JOBS_ENABLED` true (the default) for the first start to build the seed.

## R3 (`SeedBuilder.VERSION` r3-1; docs/spec/r3.md 5.8, 6.1, 8.4, 9)

- The seed turns the SEED tenant's AI switch on (`platform_set_ai_enabled`, V166); clones and the month-end tenant
  inherit it. `app.ai.mode` still decides.
- Sixth sample: `pcb-statement-2026-12-02.xlsx` (`DecemberBank`, tour step `R3-B`), beside the R1 world: the R1 manifest
  and labels do not change.
- `LayoutPack` (feature A, 4 dev and 6 held-out), `LeftoverPack` (feature B, 40 and 80), `DetectorPack` (8.4) and
  `RushPack` (9.2) live in `seed.generator`. `EvalExport <evalDir>` writes `eval/**/items` and the held-out locks; it
  refuses to replace a frozen set. A lock's `commit` is null: the sets were frozen before a commit existed.
- Held-out layouts and leftovers have no authored model answers, on purpose.
- `app.seed.world=detector-held-out` builds the seed from `DetectorPack` (only `DetectorEvalIT` uses it, with
  `app.seed.stages=r1` and a Postgres container of its own).
- Rush: orders start at `#SB20001` (r3.md's `#SB8435` belongs to R2a's own-rider orders), and its bank file has the
  reference `DTB-RUSH-20261202`. Store events, fulfilments and courier events are sent as three waves, eight producers
  each. Besides `rush.progress` and `rush.completed` the topic sends `rush.failed {runId}`.
- Detector labels: one per evidence key. A case that breaks several rules carries several labels (`caseId`). The hard
  overcharges' 1.01 to 1.50 EGP includes VAT, as `exposure_minor` does.
