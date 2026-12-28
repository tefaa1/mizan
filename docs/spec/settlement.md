# Settlement: contracts, fee audit and remittance verification (`app.mizan.settlement`, lane C)

Internal design of the settlement module for the build phase. The cross-module contract is SPEC 4.2-4.4, 5.5 and
5.5a; behaviour is PRODUCT 4.1 steps 5-7 and 5.4; the planted data is generator.md 4 and 7. Where this file and the
SPEC disagree, the SPEC wins and this file is corrected.

Status (build phase, R1 done): V50/V51; the public API incl. `SettlementSeedApi`; `ProviderContractService`, the
`settlement.process-statement` handler (`ProcessStatementHandler`, pure `StatementSettler`, `SettlementStore`,
`SettlementPosting`, `EventAssembler`), `FootingDecisions`, `SettlementQueries`; the five endpoints; tests
`GeneratedStatementsSettlementTest` (every generated statement) and `ProcessStatementIT`. Class names differ from the
plan of section 1 (matcher, duplicates and footing live in `StatementSettler`; drafts in `SettlementPosting`).

## 1. Package layout

| Package | Contents |
|---|---|
| `app.mizan.settlement` (public, additive only) | `ContractTerms` (SPEC 5.5a), `NewContractVersion`, `ContractVersion`, `ProviderContracts`, `RemittanceVerified`, `StatementRevised`, `SettlementJobs`, enums `ProviderKind`, `FeeType`, `MatchMethod`, `LineRole`, `SettlementLineStatus`, `SettlementExceptionType` |
| `app.mizan.settlement.web` | `ProvidersController`, `StatementSettlementController`, DTO records, `SettlementPermissions` |
| `app.mizan.settlement.internal` (build) | `ProviderContractService` (implements `ProviderContracts`; delete `UnimplementedProviderContracts`), `ContractStore`, `ProcessStatementHandler` (`JobHandler`), `StatementLoader`, `ShipmentMatcher`, `FeeSchedule`, `FeeAuditor`, `CodExpectation`, `DuplicateFinder`, `Footing`, `SettlementLineStore`, `EventAssembler`, `ExceptionAssembler`, `FootingDecisions`, `SettlementQueries` |

Dependencies (SPEC 4.1): platform (jobs, audit, clock, calendar, entity context, parties, problems), intake (payload
records `StatementPublished`, `TransitionStatement`; views `intake.v_statement`, `v_statement_line`,
`v_import_file`), ledger (`BusinessEvents.submit`, `ledger.v_open_item`), disputes (payload `RaiseExceptions`,
`ExceptionDraft`), commerce only through `commerce.v_shipment`, `v_shipment_line`, `v_cod_change` (SQL). Tax is not
used in R1: the fee VAT rate is the contract's `vatRateBp`. SPEC 1.1 mentions a `StatementPublishedListener`; SPEC 4.2
replaced it with the job `settlement.process-statement`, which is what settlement implements (D14).

## 2. Data model (V50)

All three tables: `tenant_id uuid not null references tenant(id) on delete cascade`, `entity_id uuid not null
references legal_entity(id) on delete cascade`, `platform_enable_rls` (FORCE, permissive `tenant_isolation`) and
`platform_enable_entity_rls` (restrictive `entity_scope`). No foreign keys into other modules' schemas; references to
intake and commerce rows are plain uuids. `created_at default now()` is a technical timestamp, never a business date.

### 2.1 `settlement.provider_contract` (append-only)
`id, tenant_id, entity_id, provider_party_id -> party, kind (COURIER|AGGREGATOR), version >= 1, effective_from date,
currency char(3), calendar_id -> business_calendar, terms jsonb, created_by -> app_user (null for the seed), created_at`.
- `unique (tenant_id, entity_id, provider_party_id, version)`; `unique (tenant_id, entity_id, id)` (composite FK target).
- `terms` is SPEC 5.5a without `rateCard` (the rows live in `rate_card_line`), checked by
  `settlement.contract_terms_valid(terms, currency)`: object; no `rateCard`; `currency` equals the column; `zones` an
  object; `extraKgMinor`, `returnFeeMinor`, `responseTimeBd` non-negative integers; `codFee {rateBp <= 10000, minMinor
  <= maxMinor}`; `refusalFee {merchantMinor, customerMinor}`; optional `aggregatorFeeMinor`, `carriers` array;
  `vatRateBp <= 10000`; `rounding.mode` HALF_UP/HALF_EVEN/DOWN/UP; `rounding.level` LINE/STATEMENT; `tolerance {minor,
  bp}`; `payout.cadence` DAILY/TWICE_WEEKLY/WEEKLY/BIWEEKLY/MONTHLY/VIA_AGGREGATOR, `payout.minimumMinor`; `lag
  {expectedBd, graceBd}`; `claimWindowsBd` keys `^[A-Z][A-Z0-9_]*$` with non-negative integer values; `liability` has
  `DEFAULT`, each rule FULL_EXPOSURE/DECLARED_VALUE_CAPPED/FLAT_CAP_BY_WEIGHT/VALUE_PLUS_SHIPPING with an optional
  integer `capMinor`. Violations raise 23514 (`provider_contract_terms_check`).
- Trigger `provider_contract_version_chain` (AFTER INSERT, row, not deferred so it runs inside
  `platform_clone_tenant`'s definer context): version n > 1 needs version n-1 of the same tenant, entity and provider,
  starting on or before it, with the same kind and currency; else 23514 with constraint `provider_contract_version_chain`.
- No `effective_to` column: it is derived in `v_contract_terms` (D2). Grants: `select, insert`.

### 2.2 `settlement.rate_card_line` (append-only)
`id, tenant_id, entity_id, contract_id, line_no >= 1, zone ^[A-Z][A-Z0-9_]*$, max_grams > 0, service (default
STANDARD), fee_type (DELIVERY|COD_COLLECTION|RETURN|REFUSAL|WEIGHT_SURCHARGE|OTHER), amount_minor >= 0`. FK `(tenant_id,
entity_id, contract_id) -> provider_contract (tenant_id, entity_id, id) on delete cascade`; unique `(contract_id,
line_no)` and `(contract_id, zone, service, fee_type, max_grams)`. Amounts are in the contract's currency. Grants:
`select, insert`.

### 2.3 `settlement.settlement_line` (one row per statement line, per revision)
Identity: `statement_id, statement_line_id (unique per tenant), line_no, statement_key, statement_date, revision`.
Parties and pricing: `provider_party_id` (statement counterparty), `carrier_party_id`, `contract_id` (composite FK).
Result: `line_role (PARCEL|ADJUSTMENT|OTHER)`, `match_method (EXACT_AWB|NORMALIZED_AWB|ORDER_NUMBER|OPEN_ITEM|NONE)`,
`status (HELD|POSTED|SUPERSEDED)`, `shipment_id, awb, awb_normalized, order_number, statement_status, return_reason,
shipment_status, billed_weight_grams, currency, cod_collected_minor, expected_cod_minor, fees jsonb,
charged_fees_minor, expected_fees_minor, charged_vat_minor, expected_vat_minor, net_minor, variance_minor,
exception_types text[], delivered_on, remit_lag_bd, superseded_by_statement_id`.
- `fees` = `{"<FeeType>": {"charged": n, "expected": n|null, "chargedVat": n, "expectedVat": n|null}}`, net of VAT.
- Checks: AWB/order matches name a shipment and other methods do not; OPEN_ITEM has an AWB;
  `status = SUPERSEDED` exactly when `superseded_by_statement_id` is set; `remit_lag_bd` needs `delivered_on`;
  `exception_types` within the six line-level types; `fees` is an object.
- Trigger `settlement_line_status_guard` (BEFORE UPDATE OF status): only HELD -> POSTED, HELD -> SUPERSEDED,
  POSTED -> SUPERSEDED; anything else raises MZ008 (409 `immutable`, detail `{rule: settlement_line_status, from, to}`).
- Grants: `select, insert, update (status, superseded_by_statement_id)`; no delete. Every other column is frozen for
  the application role, so a settled line never changes its audit result.

### 2.4 Clone steps (`tenant_clone_step`, range 5000-5999)
`5000 clone_settlement_provider_contract` (ordered by entity, provider, version, so the chain trigger sees version
n-1 first), `5010 clone_settlement_rate_card_line`, `5020 clone_settlement_settlement_line`. Every id is remapped with
`remap_id(old, target)` (Java `Ids.remap`), including `statement_id`, `statement_line_id`, `shipment_id`,
`superseded_by_statement_id`, party, calendar, contract and user ids, so the sandbox copy joins the sandbox copies of
intake, commerce and platform rows.

## 3. Views (V51, all `security_invoker`, granted select)

SPEC 4.4 columns come first and in SPEC order; additions follow (D9).

| View | SPEC columns | Added |
|---|---|---|
| `v_contract_terms` | `provider_party_id, provider_code, provider_kind, contract_id, version, effective_from, effective_to, currency, tolerance_minor, tolerance_bp, rounding_mode, rounding_level, expected_lag_bd, grace_bd, claim_windows, liability_rule, response_time_bd, calendar_id` | `tenant_id, entity_id, vat_rate_bp, payout_cadence, payout_minimum_minor, aggregator_fee_minor, carriers, terms` |
| `v_settlement_line` | `id, statement_id, statement_line_id, shipment_id, awb, carrier_party_id, match_method, status, cod_collected_minor, expected_cod_minor, fees, variance_minor, exception_types` | every other column of the table |
| `v_provider_lag` | `provider_party_id, sample_size, p50_bd, p90_bd, source` | `tenant_id, entity_id, contract_id, expected_lag_bd, grace_bd, threshold_bd, as_of_date` |

- `effective_to = lead(effective_from) over (partition by tenant, entity, provider order by version) - 1`; null for
  the latest version. The version in force on day d is the highest version with `effective_from <= d`; a version
  replaced before it took effect has `effective_to < effective_from` and is never in force. Readers select
  `effective_from <= :d and (effective_to is null or effective_to >= :d)`, which yields at most one row.
- `liability_rule` is the whole `liability` object (rule per exception type plus `DEFAULT`); `claim_windows` is
  `claimWindowsBd`. Disputes reads both from here, never through Java (SPEC 1.1).
- `v_provider_lag`, per tenant, entity and statement counterparty (the aggregator for aggregator parcels):
  samples = `remit_lag_bd` of POSTED lines whose `statement_date` lies in `(as_of - 180, as_of]`, `as_of =
  tenant.as_of_date` (SQL twin of `AppClock.today()`). With 30 or more samples: `source = HISTORY`, `p50_bd`/`p90_bd`
  = `round(percentile_cont(0.5|0.9) within group (order by remit_lag_bd), 1)`. Below 30: `source = CONTRACT` and both
  equal `lag.expectedBd` of the version in force on `as_of`. A provider without contract and below 30 samples has no
  row. `threshold_bd = floor(p90_bd + grace_bd)` is the overdue threshold the detector should use (Swift: 25 + 3 = 28).

## 4. Contract versions

- Stored form: terms without `rateCard` plus one `rate_card_line` per rate-card row (`line_no` = array position). A
  reader reassembles with `ContractTerms.withRateCard(rows ordered by line_no)`; the result equals the SPEC 5.5a file
  (tested on the five seed contracts).
- `ProviderContracts.createVersion(NewContractVersion)` (also used by the seed builder) in one transaction:
  1. `entity = request.entityId()`; `select id, kind from party where id = :provider` must be a PROVIDER party in the
     tenant, else 422 `contract_invalid` (`detail: provider`).
  2. `select pg_advisory_xact_lock(hashtextextended('settlement:contract:' || :entity || ':' || :provider, 0))`.
  3. `latest = select coalesce(max(version), 0) from settlement.provider_contract where entity_id = :entity and
     provider_party_id = :provider`; `latest <> expectedLatestVersion` -> 412 `stale_version`.
  4. Bean Validation on `ContractTerms` (400 `validation_failed` at the controller; the service re-validates and
     answers 422 `contract_invalid`). Cross-member rules: every rate-card zone is a key of `zones`; for AGGREGATOR,
     `aggregatorFeeMinor` and `carriers` present and every carrier code is a PROVIDER party; for COURIER,
     `carriers` absent and `rateCard` has at least one DELIVERY row unless `payout.cadence = VIA_AGGREGATOR` is
     combined with an aggregator that lists it (the LOTUS/CANAL contracts have full rate cards, so this never bites
     the seed); `rateCard` keys `(zone, service, feeType, maxGrams)` unique.
  5. Dates: version 1 may start on any date (go-live contracts start in the past: SWIFT 2024-01-01). Version n > 1
     must start on or after `AppClock.today()` and on or after version n-1's `effective_from`, else 422
     `contract_retroactive` (fees already audited are never re-priced; D3). Kind and currency equal version n-1's,
     else 409 `contract_kind_changed`.
  6. `calendar_id = coalesce(request.calendarId, platform_entity_calendar(entity))`.
  7. Insert the contract row (`terms = json(terms without rateCard)`), then the rate-card rows (one multi-row insert).
  8. `AuditLog.recordForEntity(entity, "settlement.contract_version_created", "provider_contract", id, "<code> v<n>
     from <date>", {providerPartyId, version, effectiveFrom, reason, previousVersion})`.
  9. Return `ContractVersion` (`latestVersion = n`).
- `inForce(entity, provider, date)`: `select ... from settlement.v_contract_terms where entity_id = :e and
  provider_party_id = :p and effective_from <= :d and (effective_to is null or effective_to >= :d)` plus the rate-card
  rows. `versions(...)`: all versions, ascending.

## 5. State machines

Every transition below writes an audit event in the transaction that makes it (PRODUCT 4: "every transition writes
an audit event"); the statement transitions are written by intake when it applies them.

### 5.1 Settlement line (`settlement_line.status`, enforced by trigger + grants)
| From | To | Trigger | Guard | Audit (subject statement) |
|---|---|---|---|---|
| (none) | POSTED | process-statement, statement foots | lines inserted with the event in one transaction | `settlement.statement_settled` |
| (none) | HELD | process-statement, footer disagrees | nothing posted | `settlement.statement_held` |
| HELD | POSTED | footing decision ACCEPT_LINES | caller has `statements:decide-footing`, is not the uploader | `settlement.footing_decided` |
| HELD | SUPERSEDED | a revision of the statement is processed | `superseded_by_statement_id` = the revision | `settlement.lines_superseded` |
| POSTED | SUPERSEDED | a revision of the statement is processed | as above; the revision posts the difference | `settlement.lines_superseded` |
Any other move (POSTED -> HELD, SUPERSEDED -> anything) raises MZ008; delete is not granted.

### 5.2 Statement transitions settlement requests (intake owns the state, job `intake.transition-statement`)
| From | To | When | actorKind | reason |
|---|---|---|---|---|
| PUBLISHED | MATCHED | lines settled (foots) | SYSTEM | `settled N lines, M exceptions` |
| MATCHED | POSTED | event submitted (same job, second enqueue) | SYSTEM | `RemittanceVerified` or `StatementRevised` |
| PUBLISHED | DOES_NOT_FOOT | footer disagrees beyond tolerance | SYSTEM | `declared X, computed Y` |
| DOES_NOT_FOOT | MATCHED | ACCEPT_LINES | STAFF | the decision reason |
| (then) MATCHED | POSTED | ACCEPT_LINES, after the event | STAFF | `RemittanceVerified` |
| POSTED, BANKED, CLOSED or DOES_NOT_FOOT | SUPERSEDED | the revision is processed | SYSTEM | `superseded by revision n` |
AWAIT_REISSUE requests no transition (the statement stays DOES_NOT_FOOT until a revision supersedes it). Both
transitions of one step are enqueued in the same transaction; intake's handler must be order-tolerant (section 12).

### 5.3 Contract versions
Append-only. "In force" is derived from dates (3, 4); there is no state column and no transition other than
"version n+1 created" (audited `settlement.contract_version_created`).

## 6. Job `settlement.process-statement`

Payload `intake.StatementPublished(statementId, entityId, kind, counterpartyId, revision, supersedesStatementId)`,
kinds REMITTANCE and WALLET. Runs in the job's transaction with the tenant and all entities bound (principal SYSTEM).
Everything below happens in that one transaction; any exception rolls back and the runner retries.

### 6.1 Load and guards
1. `pg_advisory_xact_lock(hashtextextended('settlement:provider:' || :entity || ':' || :counterparty, 0))`: one
   provider's statements settle one at a time (duplicate detection and revisions read each other's lines).
2. Idempotency: `select count(*) from settlement.settlement_line where statement_id = :id` > 0 -> return.
3. `select * from intake.v_statement where id = :id`; missing -> retry (intake not committed yet is impossible since
   the job is enqueued in intake's transaction, so missing = deleted sandbox: return). `state` must be PUBLISHED, else
   return (already moved by someone else; log at WARN).
4. Predecessor (`supersedes_statement_id` not null): its lines must exist, or its state must not be PUBLISHED. If it is
   PUBLISHED without lines, throw `PredecessorPending` (retry with backoff; its own job is queued).
5. `lines = select * from intake.v_statement_line where statement_id = :id order by line_no`.

### 6.2 Reading a line (canonical payload from intake, section 12)
`line_type` PARCEL or ADJUSTMENT (anything else -> role OTHER, carried with its amount, no audit). PARCEL members of
`payload`: `orderNumber, eventDate, status, returnReason, weightGrams, zone, codMinor, fees {DELIVERY, COD_COLLECTION,
RETURN, REFUSAL, WEIGHT_SURCHARGE, OTHER}, vatMinor, netMinor`; `awb`, `awb_normalized`, `carrier_code` from columns;
`amount_minor` = `netMinor`. ADJUSTMENT: `adjustmentKind` (CLAIM_RECOVERY|PROVIDER_AP_OFFSET|OTHER), `reference`,
`openItemKey`, `amount_minor` signed. A PARCEL line whose `codMinor - sum(fees) - vatMinor <> netMinor` is kept as
printed and flagged in `fees` evidence (`printedNetMismatch`); footing (6.9) catches the statement-level effect.

### 6.3 Matching (`ShipmentMatcher`)
Candidates are `commerce.v_shipment` rows of the entity whose `provider_party_id` = statement counterparty. In order:
1. EXACT_AWB: `awb = :awb`.
2. NORMALIZED_AWB: `awb_normalized = :awbNormalized` (both sides normalized by the platform text helper).
3. ORDER_NUMBER: digits of `order_number` (Arabic-Indic and Eastern digits canonicalized, prefix such as `SB`
   dropped) equal the digits of the line's order number, and exactly one candidate qualifies after dropping shipments
   that already have a current (HELD or POSTED) line in another statement chain. Nile's new layout (`٨١٩٦`) relies on
   this only when the AWB fails.
4. OPEN_ITEM: no shipment, but `ledger.v_open_item` has `item_key in ('SHIPMENT:' || awb, 'SHIPMENT:' ||
   awbNormalized)` with `closed_on is null` (a go-live pending-COD item without a backfilled shipment).
5. NONE: UNKNOWN_SHIPMENT (6.8). An AWB that exists under another provider stays NONE (evidence
   `otherProviderShipmentId`).
`carrier_party_id`: aggregator statements -> the party whose code is `carrier_code` (else the shipment's
`carrier_party_id`); courier statements -> the counterparty.

### 6.4 Contract selection
The pricing contract is the carrier's (aggregator lines) or the counterparty's version in force on the shipment's
`picked_up_on` (else the payload `eventDate`, else the statement date). For aggregator lines the aggregator's own
version in force on the same date supplies `aggregatorFeeMinor` (fee type OTHER). No contract in force -> every
`expected` is null, no fee exception, `contract_id` null (D11).

### 6.5 Expected fees (`FeeSchedule`, generator.md 4)
- Zone: `v_shipment.zone` if it is a key of `terms.zones`; else the key whose governorate list contains it (canonical
  case- and Arabic-insensitive compare); else the payload `zone` (ShipHub prints zone codes); else unknown -> DELIVERY
  expected null.
- Weight = `declared_weight_grams`. DELIVERY = the first band (`rate_card_line`, fee_type DELIVERY, service STANDARD,
  zone) with `max_grams >= weight`; above the largest band: largest amount + `extraKgMinor` x ceil((weight -
  max) / 1000).
- COD_COLLECTION on the statement COD: 0 when COD <= 0; else clamp(round(COD x rateBp / 10000), minMinor,
  maxMinor) with the contract rounding mode.
- RETURN = `returnFeeMinor`; REFUSAL = `refusalFee.merchantMinor`; OTHER = the aggregator's `aggregatorFeeMinor`.
- Fees expected per kind and status (status = the feed's final status when it conflicts, 6.7; else the statement's):

| Kind / status | Expected fee types |
|---|---|
| FORWARD DELIVERED | DELIVERY, COD_COLLECTION |
| FORWARD PARTIALLY_DELIVERED | DELIVERY, COD_COLLECTION, RETURN |
| FORWARD RETURNED, reason REFUSED | DELIVERY, REFUSAL, COD_COLLECTION (on the refusal fee collected) |
| FORWARD RETURNED, reason UNREACHABLE or none | DELIVERY, RETURN |
| EXCHANGE | DELIVERY, COD_COLLECTION, RETURN |
| RETURN_PICKUP | RETURN |
| CASH_COLLECTION | DELIVERY, COD_COLLECTION |
| aggregator line | the above per the carrier contract + OTHER |
A fee type charged but not expected has expected 0. WEIGHT_SURCHARGE is audited together with DELIVERY (charged
DELIVERY + WEIGHT_SURCHARGE against expected DELIVERY).

### 6.6 VAT, rounding and the fee audit (`FeeAuditor`)
- Expected VAT per fee = round(expected x vatRateBp / 10000, contract mode). LINE level is R1; STATEMENT level (round
  once on the statement total) is parsed and stored but audited as LINE until R2 (D10).
- Charged VAT per fee: statements print one VAT figure per line. Allocate round(charged fee x rate) to each fee and
  put the residual (printed VAT - sum) on the largest charged fee (ties: FeeType order). Deterministic, and exact on
  generator data.
- Tolerance for an amount e: `max(tolerance.minor, round(e x tolerance.bp / 10000))` (seed: 1.00).
- FEE_OVERCHARGE per fee type when `charged - expected > tolerance(expected)`; exposure = (charged - expected) +
  (chargedVat - expectedVat). Undercharges only feed `variance_minor`.
- WEIGHT_BAND_DISPUTE replaces FEE_OVERCHARGE for DELIVERY when the overcharge holds and either the billed weight
  (payload `weightGrams`) falls in a higher band than the declared weight, or the charged DELIVERY equals the amount of
  a higher band of the same zone (extra-kg steps up to 30 kg included). generator.md decision 4: the planted Nile
  overcharges match no CAIRO band, so they stay FEE_OVERCHARGE.
- Planted checks: NE7204107783 DELIVERY 55.00 vs 40.00 -> 15.00 + 2.10 = 17.10; NE7204109327 65.00 vs 40.00 -> 25.00
  + 3.50; NE7204109167 COD fee 16.74 vs 8.37 -> 8.37 + 1.17 (VAT 234 vs 117).

### 6.7 Expected COD, SHORT_COLLECTION, STATUS_CONFLICT (`CodExpectation`)
- Base COD before out-for-delivery, from `commerce.v_cod_change` ordered by `seq`: the `new_minor` of the last change
  with `before_out_for_delivery`; else, when changes exist only after OFD, the `old_minor` of the first change; else
  `v_shipment.expected_cod_minor`. Independent of how commerce maintains `expected_cod_minor`.
- Explained expectation by status: DELIVERED -> base; PARTIALLY_DELIVERED -> base - sum over `v_shipment_line` of
  (gross - HALF_UP(gross x delivered_qty / qty)); RETURNED/REFUSED -> `coalesce(final_cod_minor, 0)` (customer
  refusal fee); RETURNED/UNREACHABLE and LOST -> 0; EXCHANGE, RETURN_PICKUP (negative), CASH_COLLECTION -> base.
- SHORT_COLLECTION when `expected - collected > tolerance(expected)`; exposure = expected - collected. An
  over-collection is a negative variance only (Swift rev1's 858.00 typo raises nothing; generator decision 5).
- Planted: NE7204109141 base 1,097.00 (the 897.00 change came after OFD) vs 897.00 -> short 200.00; NE7204109229
  737.00 (change before OFD) -> none; NE7204109219 1,007.00 - 279.00 = 728.00 -> none; NE7204109289 refused, 50.00
  collected -> none.
- STATUS_CONFLICT only when the shipment's status is final (DELIVERED, PARTIALLY_DELIVERED, RETURNED, LOST) and the
  classes differ: {DELIVERED, PARTIALLY_DELIVERED} vs {RETURNED, LOST} (EXCHANGE/CASH_COLLECTION count as
  delivered, RETURN_PICKUP as returned). A non-final feed status never conflicts (the feed may lag). Expectations use
  the feed status (commerce is the record of status); exposure = max(0, variance).
- `variance_minor` = (expected COD - expected fees - expected VAT) - printed net; null when unmatched or unpriced.

### 6.8 DUPLICATE_CHARGE and UNKNOWN_SHIPMENT (`DuplicateFinder`)
- Same `awb_normalized` and fee type charged > 0 twice within the statement (the later line flagged), or on a current
  (HELD/POSTED) line of the same provider with another `statement_key` (revisions of the same key are not
  duplicates). Component = fee type; exposure = fee + its VAT.
- COD credited twice: the same AWB with COD > 0 on another current statement of the provider. Component `COD`,
  exposure 0 (the merchant holds the cash; the ledger credits the second time to `OVERPAY:`).
- UNKNOWN_SHIPMENT for every PARCEL line matched NONE; exposure = charged fees + VAT. Its COD still posts (ledger:
  `OVERPAY:{statementKey}`).

### 6.9 Footing (`Footing`)
`computed = sum(net_minor of all lines incl. adjustments)`; `declared = v_statement.declared_net_minor`. Foots when
declared is null (no footer: intake verified by another oracle) or `|declared - computed| <= tolerance.minor` of the
counterparty's contract in force on the statement date (0 without a contract). Otherwise
STATEMENT_DOES_NOT_FOOT with exposure `max(0, declared - computed)`.

### 6.10 Lag samples
For PARCEL lines matched to a shipment with `delivered_on` and COD > 0: `remit_lag_bd =
platform_business_days_between(counterparty contract calendar, delivered_on, statement_date)`. A revision copies the
lag of the superseded line of the same AWB (the first remittance date counts); AWBs new in the revision get their own.

### 6.11 Persist, publish, raise (foots)
1. Insert every line (multi-row insert) with `status = POSTED`, `revision = v_statement.revision`.
2. No predecessor, or a predecessor without POSTED lines: `BusinessEvents.submit(BusinessEventDraft(entity,
   "RemittanceVerified", RemittanceVerified.eventKey(id), statementDate, "settlement", "statement", id,
   RemittanceVerified(...)))`. `lines` = every PARCEL line (`shipmentId` null when unmatched) with
   `fees[{feeType, netMinor = charged, vatMinor = allocated charged VAT}]` for charged fees > 0; `adjustments` = the
   ADJUSTMENT lines; `netMinor` = computed net (the record re-checks the identity).
3. Predecessor with POSTED lines: diff per AWB (key `awb_normalized`, else `line-<n>` for AWB-less lines) against the
   predecessor's POSTED lines: COD delta, per fee type net and VAT deltas; drop all-zero lines; adjustments diffed by
   `(kind, reference, openItemKey)`. Submit `StatementRevised` with `banked = predecessor state in (BANKED, CLOSED)`
   and `netDeltaMinor = computed net - predecessor computed net`. Swift rev2 - rev1 = 39,008 = 390.08 (tested).
4. Predecessor lines (HELD or POSTED): `update settlement.settlement_line set status = 'SUPERSEDED',
   superseded_by_statement_id = :id where statement_id = :pred and status <> 'SUPERSEDED'`; audit
   `settlement.lines_superseded`; enqueue `intake.transition-statement(pred, <its state>, SUPERSEDED, SYSTEM, ...)`.
5. Exceptions: enqueue `disputes.raise-exceptions(RaiseExceptions(drafts))` when there are drafts (6.12).
6. Enqueue `transition-statement(id, PUBLISHED, MATCHED)` then `(id, MATCHED, POSTED)`.
7. Audit `settlement.statement_settled` (`{lineCount, matched, unmatched, exceptions, netMinor, eventKey}`).

Held path (does not foot): insert the lines HELD, raise the line exceptions plus STATEMENT_DOES_NOT_FOOT, enqueue
`(id, PUBLISHED, DOES_NOT_FOOT)`, audit `settlement.statement_held`; no business event. A predecessor is superseded
only when the revision posts, or by ACCEPT_LINES of the revision.

### 6.12 Exception drafts (`ExceptionAssembler`)
`ExceptionDraft(entityId, type, evidenceKey, providerPartyId = counterparty, shipmentId, awb, statementId,
statementLineIds, exposureMinor, currency, triggerDate = statement date, evidence)`. Disputes deduplicates per
evidence key, computes claimable and deadline from `v_contract_terms`.

| Type | Evidence key | Evidence members |
|---|---|---|
| FEE_OVERCHARGE | `FEE_OVERCHARGE:{prov}:{statementRef}:{awb}:{feeType}` | charged, expected, chargedVat, expectedVat, tolerance, contractId, zone, weight |
| WEIGHT_BAND_DISPUTE | `WEIGHT_BAND_DISPUTE:{prov}:{statementRef}:{awb}` | declaredGrams, billedGrams, declaredBand, chargedBand, amounts |
| SHORT_COLLECTION | `SHORT_COLLECTION:{prov}:{awb}` | base, codChanges, partial/refusal adjustments, expected, collected |
| STATUS_CONFLICT | `STATUS_CONFLICT:{prov}:{awb}` | statementStatus, shipmentStatus, eventDate |
| DUPLICATE_CHARGE | `DUPLICATE_CHARGE:{prov}:{statementRef}:{awb}:{component}` | other statementId/lineId, component, amount |
| UNKNOWN_SHIPMENT | `UNKNOWN_SHIPMENT:{prov}:{statementRef}:{awb or line-N}` | orderNumber, otherProviderShipmentId |
| STATEMENT_DOES_NOT_FOOT | `STATEMENT_DOES_NOT_FOOT:{statementKey}` | declared, computed, difference, tolerance |
`{prov}` is the counterparty code; revisions reuse the keys, so a re-issue never duplicates an exception.

### 6.13 WALLET statements
R1 matches and posts them like remittances (role PARCEL per transaction with an order or AWB reference) but audits no
fees without a contract (expected null). Wallet providers get contracts in R2.

## 7. Endpoints (entity = `EntityContext.requireEntityId()`; RLS also applies)

| Endpoint | Permission | Flow |
|---|---|---|
| `GET /api/providers?page&size` | `settlement:read` | Providers with at least one contract version in the entity, `PageResponse` ordered by code: `v_contract_terms` grouped per provider; `currentContract` = in force on today; `nextContract` = latest version if its `effective_from` > today; `lag` from `v_provider_lag`; `carriers` from terms. |
| `GET /api/providers/{id}/contract?version` | `settlement:read` | In force on today, or the given version; 404 `not_found` when absent. Body `ProviderContractResponse` (terms with rate card, `versions` list with `inForce`). Header `ETag: "<latest version>"`. |
| `PUT /api/providers/{id}/contract` | `contracts:manage` | `If-Match` required (400 when missing; `"0"` for a first version); parse the quoted integer (400 `validation_failed` if malformed); `ProviderContracts.createVersion(new NewContractVersion(entity, id, kind, effectiveFrom, calendarId, terms, ifMatch, reason))`; 201 with `Location: /api/providers/{id}/contract?version=n` and `ETag: "n"`. Errors 412 `stale_version`, 422 `contract_invalid`, 422 `contract_retroactive`, 409 `contract_kind_changed`. |
| `GET /api/statements/{id}/settlement?cursor&size&onlyExceptions` | `settlement:read` | `intake.v_statement` row (404 unless kind REMITTANCE/WALLET in the entity). No settlement lines yet -> status PENDING, empty page. Else header status = HELD/POSTED/SUPERSEDED from the lines; `footing` from `declared_net_minor`, the computed sum and the latest `settlement.footing_decided` audit event; `totals` over all lines (one aggregate query); lines keyset-paged on `line_no` (`cursor` = base64 of the last line_no, `size` 1-500), `onlyExceptions` -> `cardinality(exception_types) > 0`. |
| `POST /api/statements/{id}/footing-decision` | `statements:decide-footing` | Lock as 6.1; statement in the entity (404) and in DOES_NOT_FOOT with HELD lines, else 409 `statement_not_held`; decider = `intake.v_import_file.uploaded_by` -> 409 `segregation_of_duties` (`rule: footing_by_uploader`). ACCEPT_LINES: HELD -> POSTED, submit `RemittanceVerified` (or `StatementRevised` against a POSTED predecessor, superseding it as 6.11.3-4), enqueue `DOES_NOT_FOOT -> MATCHED`, `MATCHED -> POSTED` (actor STAFF). AWAIT_REISSUE: no change. Both audit `settlement.footing_decided` (`{decision, reason, declared, computed}`) and answer `FootingDecisionResponse`. A second decision after ACCEPT_LINES is 409 `statement_not_held`. |

Errors are problem+json (`Problems`/`DomainException`); permission failures are 403 `forbidden`.

## 8. Edge cases
- Re-run of a job (at-least-once): the idempotency check and `unique (tenant_id, statement_line_id)` make the second
  run a no-op; the business event key is unique in the ledger.
- Revision processed before its predecessor: retried until the predecessor has lines (6.1.4).
- Revision of a HELD statement: the predecessor's lines go HELD -> SUPERSEDED; the revision posts a full
  `RemittanceVerified` (nothing was posted before).
- Revision of a BANKED statement: intake already took the STATEMENT_REVISION approval before publishing; settlement
  sets `banked = true`; a lower net goes to `OVERPAY:` in the ledger.
- Statement with no lines or only adjustments: posts (net may be negative: the ledger opens `PROVIDER_AP:`).
- Negative line nets (RTO, refusals) are normal; negative statement nets are posted as-is.
- AWB present twice in one statement with different fee types (delivery line, later return line): both lines settle;
  DUPLICATE_CHARGE only for the same fee type.
- A contract version created today with `effective_from` today prices pickups from today; earlier pickups keep the
  older version (pricing date = pickup date).
- Currency: every amount on a statement is in its currency; a contract in another currency -> no pricing (expected
  null, evidence `currencyMismatch`), never a conversion.
- Sandbox clone: lines, contracts and rate cards are copied with remapped ids (2.4); `platform_delete_tenant` removes
  them by cascade.

## 9. Error codes
`stale_version` 412; `contract_invalid` 422; `contract_retroactive` 422; `contract_kind_changed` 409;
`statement_not_held` 409; `segregation_of_duties` 409 (`rule: footing_by_uploader`); `not_found` 404;
`immutable` 409 (MZ008 from the status guard); `validation_failed` 400; `forbidden` 403.

## 10. Audit actions
`settlement.contract_version_created`, `settlement.statement_settled`, `settlement.statement_held`,
`settlement.lines_superseded`, `settlement.footing_decided`; subject `statement` (statement id) or `provider_contract`.

## 11. Test plan
Unit (Surefire):
- `ContractTermsTest` (done): five seed contracts read, validate and write back unchanged; stored form; validation
  messages.
- `SettlementEventsTest` (done): event member names and keys; net identity; Swift rev2 delta 39,008.
- `SettlementPermissionsTest` (done).
- `FeeScheduleTest`: every row of generator.md 4 (bands, +kg, COD fee clamps, refusal with and without customer fee,
  aggregator OTHER fee), the three planted overcharges and their exposures, VAT allocation residuals.
- `CodExpectationTest`: the four 7.2/7.3 Nile cases, exchange, return pickup, cash collection, unreachable.
- `ShipmentMatcherTest`: exact, normalized, Arabic-Indic order number, ambiguous order number -> NONE, open item.
- `SettlementLifecycleTest` (the state-machine test PRODUCT 4 asks for), replaying the R1 tour: step 5 Swift
  SWF-2026-10 rev1 -> lines POSTED, PUBLISHED -> MATCHED -> POSTED, no exceptions; step 6 Nile NE-20261126 -> POSTED,
  exactly SHORT_COLLECTION NE7204109141 and FEE_OVERCHARGE NE7204109327 (DELIVERY) and NE7204109167 (COD_COLLECTION);
  step 7 Swift rev2 -> rev1 lines POSTED -> SUPERSEDED, rev1 POSTED -> SUPERSEDED, rev2 PUBLISHED -> MATCHED -> POSTED,
  `StatementRevised` with the four AWB deltas and `banked = false`. Plus the paths the tour does not use: PUBLISHED ->
  DOES_NOT_FOOT with HELD lines; ACCEPT_LINES (HELD -> POSTED, DOES_NOT_FOOT -> MATCHED -> POSTED); AWAIT_REISSUE then
  a revision (HELD -> SUPERSEDED, DOES_NOT_FOOT -> SUPERSEDED); every illegal move rejected.
Integration (Failsafe, Testcontainers):
- `SettlementContractIT` (done, 13 tests): schema, SPEC view columns, FORCE RLS + entity policy, security_invoker,
  grants, terms check, version chain, status guard, tenant/entity isolation, lag fallback (29 samples -> CONTRACT,
  30 -> HISTORY 15.5/27.1/29), clone steps on a test seed and the demo seed.
- `SettlementApiContractIT` (done): OpenAPI paths and tag, 403/501 per endpoint, If-Match required, validation.
- `ProcessStatementIT`: insert intake/commerce/ledger rows directly (owner JDBC), run the handler, assert lines, the
  business event row, enqueued jobs (types, payloads), audit events; idempotent re-run; predecessor pending retry.
- `ProviderContractsIT`: If-Match/412, retroactive, kind change, ETag, rate-card round trip, audit.
- `FootingDecisionIT`: SoD, both decisions, 409 on a posted statement.
- `SettlementTourIT` (with the seed lane): the generated Swift/Nile files end to end through intake.

## 12. Needs from other lanes
- intake: (a) the canonical REMITTANCE payload of 6.2 and `line_type` PARCEL/ADJUSTMENT; (b) transitions PUBLISHED ->
  DOES_NOT_FOOT, DOES_NOT_FOOT -> MATCHED, {POSTED, BANKED, CLOSED, DOES_NOT_FOOT} -> SUPERSEDED requested by
  settlement; (c) an order-tolerant `intake.transition-statement` handler (current = to: no-op; current earlier than
  from: retry); (d) intake does not mark the predecessor SUPERSEDED at publish (settlement requests it, so it can read
  BANKED first); (e) the job type literal `settlement.process-statement` with `StatementPublished`.
- commerce: `v_shipment.zone` (zone code or governorate; both handled), `final_cod_minor` = customer refusal fee
  collected for refusals, `v_cod_change.before_out_for_delivery`, `RETURN_PICKUP` expected COD negative.
- ledger/postingrules: the `currency` member and adjustment kinds CLAIM_RECOVERY/PROVIDER_AP_OFFSET/OTHER of
  `RemittanceVerified`; the claim-recovery open-item key format.
- disputes: accept UNKNOWN_SHIPMENT and WEIGHT_BAND_DISPUTE drafts with exposure 0 allowed; read claim windows and
  liability from `v_contract_terms.claim_windows` and `liability_rule` (whole objects); use `v_provider_lag.threshold_bd`
  (or p90_bd + grace_bd) for DELIVERED_NOT_REMITTED.
- seed: create contracts through `ProviderContracts.createVersion` (version 1, `expectedLatestVersion = 0`) with the
  JSON of `/seed/contracts`.

## 13. Decisions
- D1 Three tables only. A footing hold is the line status HELD; the decision itself is an audit event
  (`settlement.footing_decided`), read back for the footing block of the settlement view.
- D2 Contracts are append-only; `effective_to` is derived; a version replaced before it took effect is never in force.
  ETag/If-Match carry the latest version number ("0" for none).
- D3 Later versions never start before the business date or the previous version: audited lines are never re-priced.
- D4 The stored terms exclude `rateCard`; rate-card rows are rows, both validated by the database.
- D5 `v_provider_lag` samples settlement's own POSTED lines (`remit_lag_bd` computed at settlement in the contract
  calendar; revisions copy the first remittance's lag), 180-day window to the tenant business date, 30-sample
  threshold, one decimal. This keeps the view inside the module instead of joining `ledger.v_open_item` and
  `commerce.v_shipment` at read time.
- D6 Matching order exact AWB, normalized AWB, unique order number, go-live open item, none.
- D7 Expected COD comes from `v_cod_change` (last value before OFD), not from the mutable `expected_cod_minor`.
- D8 Charged VAT is allocated per fee with the residual on the largest fee.
- D9 Views add `tenant_id`, `entity_id` and convenience columns after the SPEC columns, never renaming.
- D10 Rounding level STATEMENT is stored and validated but audited as LINE in R1.
- D11 No contract in force -> no fee audit for the line (expected null), never a guessed price.
- D12 Trigger date of every settlement exception = the statement date (Nile NE7204107783 deadline 2026-12-06, inside
  the 1-5 BD window of SPEC 6.3).
- D13 Statement transitions are enqueued pairwise in one transaction; intake applies them order-tolerantly.
- D14 SPEC 4.2's job replaces SPEC 1.1's `StatementPublishedListener`.
- D15 One advisory lock per (entity, provider) serializes statement settlement and footing decisions.
- D16 `settlement_line` grants column-level UPDATE on `status` and `superseded_by_statement_id` only; the status
  trigger enforces the lifecycle even for the owner role.
- D17 The printed net wins: when the statement's printed line nets differ from COD - fees - VAT, the event carries an
  OTHER adjustment with reference `PRINTED-NET:<statementKey>` so `RemittanceVerified.netMinor` equals the printed net.
- D18 Exception drafts are enqueued as JSON objects in the `ExceptionDraft` shape (not through its constructor), so the
  exposure-0 drafts of 12 (UNKNOWN_SHIPMENT without fees, the COD part of a duplicate) can be sent; disputes must accept
  exposure >= 0.
- D19 Footing decisions request DOES_NOT_FOOT -> MATCHED -> POSTED with actor kind HUMAN (`TransitionStatement` accepts
  HUMAN/RULE/AI/SYSTEM; the earlier "STAFF" is not one of them).
- D20 SHORT_COLLECTION is raised only when the collection is explained (feed status final, or the statement says
  DELIVERED, or a non-FORWARD kind); a feed still in transit with a DELIVERED statement line is a STATUS_CONFLICT.
- D21 Fee audit and expected COD only for shipment-matched lines; OPEN_ITEM and NONE lines are unpriced. An aggregator
  line is priced with the named carrier's contract plus the aggregator's own `aggregatorFeeMinor` (OTHER); without
  either contract it is unpriced.
- D22 PUT contract without If-Match answers 428 `if_match_required` (`Problems.ifMatchVersion`); the OpenAPI document
  still lists the header as required.
- D23 The predecessor's SUPERSEDED transition is requested from the state the predecessor is in (POSTED, BANKED,
  CLOSED or DOES_NOT_FOOT); a predecessor still PUBLISHED without lines makes the job retry (`PredecessorPending`).
- D24 Refusal fees: expected COD of a RETURNED/REFUSED shipment is max(`refusal_fee_minor`, `final_cod_minor`).
- D25 (fixer finding M3) A statement whose matched, final, COD-bearing parcel has a delivery event commerce has not
  submitted yet (`commerce.v_shipment.business_event_key` with no `ledger.v_business_event`, and no open
  `SHIPMENT:` item) waits: `PROCESS_STATEMENT` re-enqueues itself 30 s later with `waitingSince` and audits
  `settlement.statement_waiting` once. Posting the remittance first would credit an absent item, so the COD went to
  OVERPAY and the later delivery opened a SHIPMENT item that never closed. After 2 h it proceeds as before (the OVERPAY
  fallback) and audits `settlement.delivery_wait_expired`. Non-final shipments (status conflicts) are not waited on.
- D26 (fixer finding M5) `StatementRevised.feeInvoiceDate` is the statement date of the first issue of the chain
  (`SettlementPosting.firstIssueDate`, following `supersedes`); the revision's fee VAT credits
  `FEEINV:{provider}:{feeInvoiceDate|yyyy-MM}`, the month the original fees were booked in. Absent in old payloads, it
  defaults to `statementDate`.

## 14. Seed hooks
- `SettlementSeedApi.installSeedContracts(entityId)` (public API, `app.mizan.settlement`): reads
  `/seed/contracts/providers.json`, creates version 1 of every listed provider's contract from its JSON file through
  `ProviderContracts.createVersion` (couriers first, then the aggregator, `expectedLatestVersion = 0`, reason "Seed
  contract"), returns one version per provider (its latest when it already had one). Idempotent: a provider with a
  version is skipped. Needs the
  PROVIDER parties (codes SWIFT, NILE, SHIPHUB, LOTUS, CANAL) and the entity's calendar; runs in a system scope with the
  tenant bound. Call it after the parties exist and before any statement is published. Tested in
  `ProcessStatementIT.db()`.
- Statements are settled by the job `settlement.process-statement` that intake enqueues at publish; the seed needs no
  other call. `SettlementTourIT` remains with the seed lane.
