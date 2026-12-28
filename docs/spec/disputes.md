# Disputes (module `disputes`, schema `disputes`): internal design

Lane C wrote this in the contracts phase. SPEC 4.2-4.4 and 5.7 and PRODUCT 4.3 (process 7) are the contract. This file
records the tables, state machines, algorithms and flows that the build phase implements, and every decision taken
where SPEC left room (section 16). Code comments cite sections 5.2, 6, 7, 9.7 and 10, so keep the numbering stable.

## 1. Scope

- Exceptions: 14 types (`ExceptionType`). Settlement and banking raise them through the `disputes.raise-exceptions`
  job. Disputes' own detectors raise DELIVERED_NOT_REMITTED and LOST_PARCEL, and they also expire exceptions and
  escalate claims.
- Claims to a provider: a frozen bilingual evidence pack, a CSV of the cited rows, and an e-mail queued in the platform
  outbox.
- Courier response files: intake kind COURIER_RESPONSE, handled by the `disputes.process-response` job.
- Recoveries and their allocation:
  - kinds: credit note, statement adjustment, bank transfer, lump sum
  - write-offs go through platform approvals
- Business events `ClaimRecovered` and `WriteOffApproved`. Their posting rules belong to the ledger lane.

Not in R1 (section 17 lists the follow-ups):
- endpoints to withdraw a claim, decide a line manually, negotiate, or assign an owner
- a goods-loss posting rule
- the leakage report (reporting, R2a)

## 2. Files

| Path | Content |
|---|---|
| `V70__disputes_tables.sql` | Schema, the five tables, the allocation trigger, grants. Every column carries a comment. |
| `V71__disputes_views.sql` | `v_exception`, `v_claim`, `v_recovery` (SPEC 4.4), `v_claim_line`, `v_recovery_allocation` |
| `V72__disputes_clone.sql` | Five clone functions in `public`, registered at ordinals 7000-7400 |
| `app/mizan/disputes/*.java` | Public API: `RaiseExceptions`, `ExceptionDraft`, `ExceptionType`, `DisputesJobs`, `Detect`, `ClaimRecovered`, `WriteOffApproved`, state and kind enums |
| `app/mizan/disputes/web/*.java` | REST contract: 2 controllers with 12 endpoints, DTO records, `DisputesPermissions` |
| `src/test/java/app/mizan/disputes/` | `DisputesApiTest`, `web/DisputesPermissionsTest`, `DisputesContractIT` |

The build phase adds `app.mizan.disputes.internal`, package-private wherever possible. It holds:
- the repositories (JdbcClient)
- the services
- the job handlers
- the approval subject handlers
- the clock listener
- the detectors
- the evidence renderer

Migrations V73-V79 stay free for build-phase additions. Those additions must be additive: new columns, views and
indexes only.

## 3. Tables

All five tables:
- carry `tenant_id` and `entity_id not null`
- have FORCE RLS with `tenant_isolation` plus the restrictive `entity_scope` policy
- have every id as UUIDv7 from `Ids.newId()`
- keep amounts as `bigint` minor units with a `currency`
- keep business dates as `date` columns that the application sets from `:today`
- use `created_at`/`updated_at` (timestamptz, default `now()`) only as technical stamps

### 3.1 `exception_item`

One row per `(tenant, entity, evidence_key)`. Column groups:
- identity and classification: `type`, `state`, `evidence_key`
- references: `provider_party_id`, `shipment_id`, `awb`, `statement_id`, `statement_line_ids uuid[]`
- money: `component` (COD/FEE/GOODS), `fee_type`, `currency`, `exposure_minor`, `exposure_vat_minor`,
  `claimable_minor`, `recovered_minor`, `written_off_minor`
- contract snapshot: `liability_rule` (the resolved rule object), `contract_id`, `contract_version`, `calendar_id`,
  `claim_window_bd`
- dates: `trigger_date`, `deadline_date`, `raised_on`, `dismissed_on`, `expired_on`, `recovered_on`, `written_off_on`
- dismissal: `dismissal_reason`, `dismissed_by`
- write-off: `write_off_prior_state`, `write_off_requested_minor`, `write_off_reason`, `write_off_requested_by`,
  `write_off_requested_on`, `write_off_approval_id`
- `version` for If-Match

Invariants the database enforces:
- `0 <= claimable <= exposure`
- `0 <= vat <= exposure`
- `recovered <= claimable`
- `recovered + written_off <= exposure`. This is `exception_item_recovered_check`, the backstop behind MZ007.
- `component = 'FEE'` exactly when `fee_type` is set
- `deadline_date >= trigger_date`
- DISMISSED needs a reason and a date
- WRITE_OFF_REQUESTED needs an amount, a prior state and a reason
- `state = 'WRITTEN_OFF'` exactly when `written_off_minor > 0`

`recovered_minor` changes only through the allocation trigger (3.5). The application role cannot update it.

### 3.2 `claim`

Columns:
- identity: `number` (`CLM-{yyyy}-{nnnn}` per entity and year; `number_year`, `number_seq`)
- parties and scope: `provider_party_id`, `state`, `currency`, `period_start`/`period_end` (min and max trigger date
  of the lines)
- lifecycle dates: `created_on`, `submitted_on`, `acknowledged_on`, `responded_on`, `escalated_on`, `settled_on`,
  `closed_on`, `withdrawn_on`
- response timing: `response_time_bd`, `response_due_on`, `provider_reference`
- evidence and e-mail: `digits`, `recipient_email`, and the three document ids (evidence pack, CSV, e-mail)
- other: `note`, `withdrawal_reason`, `created_by`, `version`

Constraints:
- `claim_submitted_check`: every state after DRAFT, except WITHDRAWN, carries `submitted_on`, `response_due_on` and
  the three documents
- WITHDRAWN needs a date and a reason
- CLOSED needs `settled_on` and `closed_on`

### 3.3 `claim_line`

An exception inside one claim. This table is needed beyond SPEC's four tables for three reasons:
- each claim keeps its own decision per line
- an exception can be claimed again after a withdrawal or a removal
- the endpoint `/lines/{exceptionId}/accept-rejection` addresses a line

Columns:
- `line_no`
- `claimed_minor`: the claimable minus the recovered amount when the line was added
- `released`: null while the line holds its exception; otherwise REMOVED (taken out of a DRAFT) or WITHDRAWN (the
  claim was withdrawn); `released_on` goes with it
- `decision` (ACCEPTED/REJECTED/PARTIAL), `accepted_minor`, `reason_code`, `decided_on`
- `decision_source` (RESPONSE_FILE/MANUAL/LUMP_SUM), `response_statement_id`, `response_line_id`
- `rejection_accepted_by`, `rejection_accepted_on`, `rejection_note`

The decision constraint:
- ACCEPTED means accepted = claimed
- REJECTED means accepted = 0
- PARTIAL means 0 < accepted < claimed

The partial unique index `claim_line_held_exception_idx (exception_id) where released is null` enforces that an
exception is held by at most one claim.

### 3.4 `recovery`

A provider document that returns money for one claim. Columns:
- `kind`, `state` (PENDING_APPROVAL only for LUMP_SUM, ALLOCATED, REJECTED)
- `document_number`, `document_date`
- amounts: `net_minor`, `vat_minor`, `amount_minor` (= net + vat), `allocated_minor` (trigger-maintained)
- keys and references: `receivable_key` (9.7), optional `statement_id`/`statement_line_id` (an adjustment line on a
  remittance statement), `attachment_document_id`
- lump sum: `proposed_allocations` (JSON, LUMP_SUM only; 9.8), `approval_request_id`
- recording: `recorded_on`, `recorded_by`, `note`, `version`

The unique index `recovery_document_idx (tenant, entity, provider, kind, document_number) where state <> 'REJECTED'`
rejects the same credit note twice.

### 3.5 `recovery_allocation` (append-only)

Columns: `recovery_id`, `claim_id`, `exception_id`, `amount_minor > 0`, `vat_minor` (0..amount), `allocated_on`,
`allocated_by`.

Composite foreign keys:
- `(recovery_id, claim_id)` references `recovery (id, claim_id)`
- `(claim_id, exception_id)` references `claim_line (claim_id, exception_id)`

So money only reaches exceptions of the recovery's own claim. `(recovery_id, exception_id)` is unique.

Trigger `disputes.recovery_allocation_apply()`, AFTER INSERT, SECURITY DEFINER, `search_path = pg_catalog, public,
pg_temp`:
1. Lock the exception row (`for update`, matched on tenant and entity of the new row). Raise 23503 if it is missing.
2. Lock the recovery row the same way. Raise 23514 if the currencies differ.
3. If `amount > claimable - recovered` or `amount > exposure - written_off - recovered`, raise **MZ007**. The detail
   is `{"exceptionId", "claimableMinor", "recoveredMinor", "amountMinor"}`, and `SqlStateProblems` maps it to 409
   `over_recovery` with `exceptionId`.
4. If `amount > recovery.amount - allocated`, raise **MZ009**, mapped to 409 `allocation_exceeds_open_amount`.
5. Add the amount to `exception_item.recovered_minor` and to `recovery.allocated_minor`.

Because both rows are locked, concurrent allocations to one exception serialize, and the running total can never
overshoot. That is the CHECK on the running total that SPEC 5.7 asks for.

### 3.6 Privileges of `mizan_app`

- USAGE on the schema. SELECT and INSERT on all five tables. No DELETE or TRUNCATE anywhere.
- UPDATE is column-level only:
  - `exception_item`: `state`, `version`, `updated_at`, the dismissal, expiry, recovery-date and write-off columns.
    Not `recovered_minor`, the amounts, the keys or the evidence.
  - `claim`: lifecycle columns.
  - `claim_line`: decision and release columns.
  - `recovery`: `state`, `approval_request_id`, `version`, `updated_at`.
  - `recovery_allocation`: none.
- Views: SELECT only.
- The trigger function is not executable by PUBLIC. It runs as the owner when the trigger fires.

## 4. Views (SPEC 4.4)

Every view is `security_invoker`. Each column list starts with `tenant_id, entity_id`, then the SPEC 4.4 columns in
SPEC order, then additions. Columns may be added in later versions but never renamed.

| View | SPEC columns | Additions |
|---|---|---|
| `v_exception` | `id, type, state, provider_party_id, shipment_id, awb, statement_id, evidence_key, exposure_minor, claimable_minor, recovered_minor, written_off_minor, currency, trigger_date, deadline_date, claim_id` | `component, fee_type, exposure_vat_minor, residual_minor, calendar_id, claim_window_bd, raised_on, dismissed_on, expired_on, recovered_on, written_off_on, write_off_requested_minor, write_off_approval_id` |
| `v_claim` | `id, number, provider_party_id, state, period_start, period_end, submitted_on, acknowledged_on, claimable_minor, accepted_minor, recovered_minor, currency` | `line_count, created_on, responded_on, escalated_on, settled_on, closed_on, withdrawn_on, response_due_on, provider_reference` |
| `v_recovery` | `id, claim_id, kind, document_number, document_date, amount_minor, allocated_minor, recorded_on` | `state, currency, provider_party_id, net_minor, vat_minor, receivable_key` |
| `v_claim_line` | not in SPEC | `id, claim_id, exception_id, line_no, released, claimed_minor, decision, accepted_minor, reason_code, decided_on, rejection_accepted_on` |
| `v_recovery_allocation` | not in SPEC | `id, recovery_id, claim_id, exception_id, amount_minor, vat_minor, allocated_on` |

How the computed columns are defined:
- `v_exception.claim_id` is the claim that holds the exception now, null when none holds it.
- `residual_minor` = exposure - recovered - written off. This is what is still open in the ledger for the exception.
- `v_claim.claimable_minor` and `accepted_minor` are sums over the held lines. A withdrawn claim reports the lines it
  held when it was withdrawn.
- `v_claim.recovered_minor` = Σ `recovery.allocated_minor` over the claim's recoveries.
- "Recovered this month" (reporting) = Σ `v_recovery_allocation.amount_minor` where `allocated_on` falls in the month.

## 5. Public API

### 5.1 Records, enums, constants

- `ExceptionDraft(entityId, type, evidenceKey, providerPartyId, shipmentId, awb, statementId, statementLineIds,
  exposureMinor, currency, triggerDate, evidence)`. The order is SPEC 4.2's. The compact constructor checks:
  - non-null ids, type and date
  - key 1-300 characters with no surrounding blanks
  - exposure > 0
  - currency `[A-Z]{3}`
  - AWB without whitespace
  - evidence is a JSON object
  - null `statementLineIds` becomes `List.of()`
- `RaiseExceptions(List<ExceptionDraft> drafts)`: at most 1000 drafts. Null becomes empty. Null elements are refused.
- `DisputesJobs`: `RAISE_EXCEPTIONS = "disputes.raise-exceptions"`, `PROCESS_RESPONSE = "disputes.process-response"`
  (payload: intake's `StatementPublished`), `DETECT = "disputes.detect"` (payload `Detect(asOf)`, dedupe key
  `detect:{asOf}`).
- Enums: `ExceptionType` (14), `ExceptionState` (10, `closable()`), `ClaimState` (9, `withdrawable()`), `RecoveryKind`,
  `RecoveryState`, `RecoveryComponent` (COD/FEE/GOODS), `ClaimLineDecision`.
- Events: `ClaimRecovered` and `WriteOffApproved` (5.4).

There is no `ExceptionSink` Java interface (SPEC 1.1 mentions one). SPEC 4.1 forbids injecting another business
module's bean, so producers enqueue `disputes.raise-exceptions` with a `RaiseExceptions` payload instead. That is
asynchronous, idempotent and retryable.

### 5.2 Evidence JSON (`ExceptionDraft.evidence`, stored verbatim in `exception_item.evidence`)

```json
{
  "summaryEn": "Delivery fee 55.00 charged, contract rate 40.00",
  "summaryAr": "رسوم توصيل 55.00 بدلاً من 40.00 حسب العقد",
  "feeType": "DELIVERY",
  "vatMinor": 210,
  "chargedMinor": 5500, "expectedMinor": 4000, "weightGrams": 250, "deliveredOn": "2026-11-05",
  "rows": [
    {"source": "STATEMENT_LINE", "reference": "NE-20261104#12",
     "fields": {"AWB": "NE7204107783", "Fee type": "DELIVERY", "Charged": "55.00"}},
    {"source": "CONTRACT", "reference": "NILE v1 CAIRO <=1000 g",
     "fields": {"Zone": "CAIRO", "Rate": "40.00"}}
  ]
}
```

- `rows` are the cited rows, in citation order. `source` is one of STATEMENT_LINE, COURIER_STATUS, BANK_LINE,
  CONTRACT. `fields` values are display text, already formatted by the producer with Latin digits. The renderer
  converts digits per document (9.5).
- `feeType` decides the component (9.1). `vatMinor` is the VAT part of the exposure and drives the VAT split of
  recoveries (9.9).
- `summaryEn`/`summaryAr` become the line text in the evidence pack, the e-mail and `ExceptionDto`. When missing,
  disputes renders a default sentence per type.
- `weightGrams` and `declaredValueMinor` feed the liability rules (9.2).
- The JSON is copied verbatim by clones. Ids inside it are never looked up; statement lines are cited through
  `statement_line_ids`, which clones remap.

### 5.3 Jobs

| Type | Enqueued by | Payload | Handler (build phase) |
|---|---|---|---|
| `disputes.raise-exceptions` | settlement, banking | `RaiseExceptions` | 9.1; at the end `enqueueOnce(DETECT, detect:{today})` |
| `disputes.process-response` | intake on publish, kind COURIER_RESPONSE | `intake.StatementPublished` | 9.6 |
| `disputes.detect` | disputes' `ClockAdvanceListener` (`Detect(to)`), the two handlers above (`Detect(today)`) | `Detect(asOf)` | 9.11, runs for every entity of the tenant |

Every handler runs bound to the job's tenant (all entities) and reads `:today` from `AppClock`. The detect handler
uses `asOf` from the payload. All handlers are idempotent:
- raising is deduplicated by evidence key
- the response job and the detectors skip lines and exceptions already in their target state

### 5.4 Business events (SPEC 4.3)

**`ClaimRecovered`**

- Key: `ClaimRecovered:{recoveryId}`. It is submitted once per ALLOCATED recovery, in the same transaction as its
  allocations.
- Members (SPEC order): `recoveryId, claimId, providerCode, kind, documentDate, receivableKey, allocations[]`, plus
  `currency`.
- Each allocation carries `exceptionId, awb, component, feeType, amountMinor, vatMinor`.
- The postings:

  | Component | Debit | Credit |
  |---|---|---|
  | COD | REMITTANCE_IN_TRANSIT `[receivableKey]` | CASH_AT_COURIER `[SHIPMENT:{awb}]` |
  | FEE | REMITTANCE_IN_TRANSIT `[receivableKey]` | COURIER_FEES (amount - vat) and INPUT_VAT_PENDING (vat) |
  | GOODS | | no rule yet (open item O-3) |

**`WriteOffApproved`**

- Key: `WriteOffApproved:{exceptionId}`. It is submitted in the approval handler's transaction.
- Members: `exceptionId, awb, component, amountMinor`, plus `feeType, providerCode, currency`.
- The postings:
  - COD: Dr COD_LOSSES / Cr CASH_AT_COURIER `[SHIPMENT:{awb}]`
  - FEE: Dr COD_LOSSES / Cr the fee receivable key (open item O-4)

## 6. Exception state machine

Every transition below:
- bumps `version`
- sets `updated_at`
- writes one audit event (`AuditLog.recordForEntity(entityId, action, "exception", id, summary, data)`). `data`
  carries `from`, `to` and the trigger's facts.

Any transition not listed returns 409 `illegal_transition` with `from` and `to`.

| From | To | Trigger | Guard | Effects | Audit action |
|---|---|---|---|---|---|
| (none) | OPEN | raise-exceptions job, DNR or LOST_PARCEL detector | evidence key new for the entity | 9.1-9.3 | `exception.raised` |
| OPEN | IN_CLAIM | `POST /api/claims` | same entity, provider and currency as the claim; not held; `claimable - recovered > 0`; `deadline_date >= :today` | a `claim_line` is inserted | `exception.claimed` |
| IN_CLAIM | OPEN | line removed from a DRAFT, or claim withdrawn | claim DRAFT, or claim withdrawable and the line has no allocation | line `released` = REMOVED or WITHDRAWN | `exception.released` |
| OPEN | DISMISSED | `POST /api/exceptions/{id}/dismiss` | state OPEN; reason 1-500 characters | `dismissal_*` | `exception.dismissed` |
| OPEN | EXPIRED | detect | `deadline_date < asOf` | `expired_on` = first business day after the deadline; then straight on to WRITE_OFF_REQUESTED (below) | `exception.expired` |
| IN_CLAIM | EXPIRED | detect | `deadline_date < asOf` and the holding claim is still DRAFT (never sent) | the line is released as REMOVED, then as for OPEN | `exception.expired` (+ `claim.line_removed`) |
| IN_CLAIM | ACCEPTED, PARTIAL, REJECTED | response row (9.6) or approved lump sum (9.8) | line held and undecided | line decision columns | `exception.decided` |
| ACCEPTED, PARTIAL | RECOVERED | allocation (9.7) | `recovered >= accepted` of the held line and, for PARTIAL, the refusal of the rest accepted (`rejection_accepted_on` set) | `recovered_on` | `exception.recovered` |
| PARTIAL | RECOVERED | `accept-rejection` | `recovered >= accepted` | as above | `exception.recovered` |
| ACCEPTED, PARTIAL, REJECTED, EXPIRED | WRITE_OFF_REQUESTED | `POST /api/exceptions/{id}/write-off-request`; detect for EXPIRED | `exposure - recovered - written_off > 0`; ACCEPTED only when the claim is SETTLED or CLOSED | `write_off_prior_state`, amount, reason; approval `WRITE_OFF` opened | `exception.write_off_requested` |
| WRITE_OFF_REQUESTED | WRITTEN_OFF | WRITE_OFF approval approved | still WRITE_OFF_REQUESTED with the same approval id | `written_off_minor += requested`, `written_off_on`; `WriteOffApproved` submitted | `exception.written_off` |
| WRITE_OFF_REQUESTED | prior state | WRITE_OFF approval rejected or cancelled | as above | request columns cleared; the request stays in the audit trail | `exception.write_off_rejected` |

Notes:
- **The claim window is a filing deadline.** An exception sent in a submitted claim no longer expires. From then on,
  the claim's response time and escalation apply (section 7). SPEC's "OPEN | IN_CLAIM -> EXPIRED" is honored for
  claims that were never sent.
- **Expiry proposes the write-off in the same transaction.** The detector moves EXPIRED to WRITE_OFF_REQUESTED itself:
  - the maker of the approval is the tenant's system user (`app_user.persona_key = 'system'`)
  - the reason is "Claim window passed on {deadline}"
  - `expired_on` stays set, so the UI shows "Expired, write-off proposed"
  - if the approval is rejected, the exception returns to EXPIRED and stays there (terminal for the detector)
- Terminal states: DISMISSED and WRITTEN_OFF. RECOVERED is terminal unless the line was capped. A capped line keeps
  its residual (exposure - claimable) open in the ledger, shown as `residual_minor`. Writing it off is open item O-6
  (not in R1).
- A DISMISSED exception keeps its evidence key, so the same anomaly is never raised again (dedupe covers every state).

## 7. Claim state machine

Commands lock the claim row (`select ... for update`) after checking If-Match. Then they lock the held exceptions in
id order, which avoids deadlocks with the allocation trigger and the detectors. Every transition bumps `version` and
writes audit `claim.<action>`.

| From | To | Trigger | Guard | Effects | Audit action |
|---|---|---|---|---|---|
| (none) | DRAFT | `POST /api/claims` | 10.4 | lines inserted, exceptions IN_CLAIM | `claim.created` |
| DRAFT | SUBMITTED | `POST /{id}/submit` | at least one held line; every held exception IN_CLAIM with `deadline_date >= :today`; recipient e-mail resolvable | 9.5 documents stored, e-mail queued, `submitted_on`, `response_due_on` | `claim.submitted` |
| SUBMITTED, ESCALATED | ACKNOWLEDGED | `POST /{id}/acknowledge` | `acknowledgedOn` between `submitted_on` and `:today` | `acknowledged_on`, `provider_reference`; from ESCALATED, `response_due_on` = acknowledgedOn + response time | `claim.acknowledged` |
| SUBMITTED | ACKNOWLEDGED | first response row (9.6) | none | `acknowledged_on` = response date; audited as a rule transition | `claim.acknowledged` |
| ACKNOWLEDGED, ESCALATED | RESPONDED | first response row or approved lump sum | at least one line decided | `responded_on` | `claim.responded` |
| SUBMITTED, ACKNOWLEDGED | ESCALATED | detect | `response_due_on < asOf` and no decision yet | `escalated_on` = first business day after `response_due_on`; reminder e-mail queued | `claim.escalated` |
| RESPONDED | NEGOTIATING | (no SPEC endpoint; O-1) | a line REJECTED or PARTIAL and not accepted | none | `claim.negotiating` |
| NEGOTIATING | RESPONDED | a revised response row | none | none | `claim.responded` |
| RESPONDED, NEGOTIATING | SETTLED | allocation, decision or accept-rejection (9.12) | settlement rule 9.12 | `settled_on` | `claim.settled` |
| SETTLED | CLOSED | accept-rejection, allocation, write-off (9.12) | closing rule 9.12 | `closed_on` | `claim.closed` |
| any state before SETTLED | WITHDRAWN | (no SPEC endpoint; O-1) | `withdrawable()` and no allocation on any line | lines released as WITHDRAWN, exceptions back to OPEN | `claim.withdrawn` |

Further rules:
- `RESPONDED -> SETTLED` may also happen straight from ACKNOWLEDGED or ESCALATED when a single response file decides
  everything and the money is already allocated. The handler applies the steps in order and audits each one.
- A response row for a claim that is already SETTLED or CLOSED is audited as `claim.response_row_unmatched` and
  changes nothing.

## 8. Recovery and line states

- **Recovery.** CREDIT_NOTE, STATEMENT_ADJUSTMENT and BANK_TRANSFER are inserted ALLOCATED, with their allocations in
  the same transaction. LUMP_SUM is inserted PENDING_APPROVAL with `proposed_allocations`. Then:
  - approved: ALLOCATED, and the allocations are inserted
  - rejected: REJECTED; its document number becomes reusable

  Audit actions: `recovery.recorded`, `recovery.allocated`, `recovery.lump_sum_proposed`, `recovery.lump_sum_rejected`.
- **Line.**
  - undecided becomes decided (ACCEPTED, PARTIAL or REJECTED) once
  - a revised response may change an undecided or REJECTED/PARTIAL decision while the claim is NEGOTIATING (O-1)
  - REJECTED and PARTIAL lines can have their refusal accepted once (`claim.rejection_accepted`)
  - released lines are history and never change again

## 9. Algorithms

### 9.1 Raising exceptions (`disputes.raise-exceptions`)

For each draft, in payload order, in one transaction per job:
1. Skip it if `(entity, evidence_key)` exists (`insert ... on conflict on constraint exception_item_evidence_key_key do
   nothing`). Count it as a duplicate in the job log.
2. Component:
   - FEE when `evidence.feeType` is present, or the type is FEE_OVERCHARGE or WEIGHT_BAND_DISPUTE. A missing feeType
     defaults to `WEIGHT_SURCHARGE` for WEIGHT_BAND_DISPUTE and to OTHER otherwise.
   - GOODS for LOST_PARCEL
   - COD otherwise
   - `exposure_vat_minor` = `evidence.vatMinor` (default 0), capped at the exposure
3. Contract terms: the `settlement.v_contract_terms` row of the provider with `effective_from <= trigger_date` and
   `effective_to` null or `>= trigger_date`, latest `effective_from`.
   - Without one (for example a BANK party for STATEMENT_GAP): `contract_id` null, window 20 business days, rule
     FULL_EXPOSURE, calendar `platform_entity_calendar(entity)`.
4. Liability and claimable amount (9.2). Window and deadline (9.3).
5. Insert the row with state OPEN, `raised_on = :today`, version 0, and write audit `exception.raised`.

Producers never send claimable amounts or deadlines (SPEC 4.2).

### 9.2 Liability rule and claimable amount

The contract's `liability_rule` maps an exception type to a rule, with `DEFAULT` as the fallback, for example:

```json
{"DEFAULT": {"rule": "FULL_EXPOSURE"},
 "DELIVERED_NOT_REMITTED": {"rule": "DECLARED_VALUE_CAPPED", "capMinor": 200000}}
```

The resolved rule is `liability_rule -> type`, else `-> 'DEFAULT'`, else `{"rule": "FULL_EXPOSURE"}`. It is stored in
`exception_item.liability_rule` as a snapshot, so a later contract change never moves an existing exception.

| Rule | claimable |
|---|---|
| FULL_EXPOSURE | exposure |
| DECLARED_VALUE_CAPPED | `min(exposure, capMinor)`, and also `min(.., evidence.declaredValueMinor)` when the producer sends it |
| FLAT_CAP_BY_WEIGHT | `min(exposure, cap of the first band with maxGrams >= evidence.weightGrams)`; without a weight, the smallest band cap |
| VALUE_PLUS_SHIPPING | `min(exposure, evidence.declaredValueMinor + evidence.shippingMinor)`; without them, exposure (R2 refines; O-5) |
| unknown rule | exposure, and the job log warns |

The R1 tour case is Swift's DNR cap of 2,000.00. SW40320058 has an exposure of 2,632.00, so its claimable is
2,000.00, and `ExceptionDto.capped = true` with `liabilityCapMinor = 200000`.

### 9.3 Deadline

- `claim_window_bd` = `claim_windows ->> type` from the contract, default 20.
- `calendar_id` = the contract's calendar, else the entity's.
- `deadline_date = platform_add_business_days(calendar_id, trigger_date, claim_window_bd)`. This is the last business
  day a claim can be filed.

The trigger date is the producer's choice:
- DNR uses `delivered_on`.
- Fee exceptions use the statement date. The planted Nile overcharge has statement date 2026-11-08; 20 business days
  give 2026-12-06, which is 2 business days after 2026-12-02. It expires on the detection run of 2026-12-16 with
  `expired_on` 2026-12-07.

`ExceptionDto.businessDaysToDeadline = platform_business_days_between(calendar_id, :today, deadline_date)`, negative
once passed. The expiring queue is
`GET /api/exceptions?expiringWithinBusinessDays=5`:

```sql
state in ('OPEN','IN_CLAIM') and deadline_date >= :today
  and deadline_date <= platform_add_business_days(calendar_id, :today, :n)
```

In the query, the horizon per distinct calendar is computed once in a CTE.

### 9.4 Claim creation and numbering

- Lines are numbered in `(trigger_date, awb, id)` order. `claimed_minor = claimable - recovered`. Recovered is 0 for
  an OPEN exception, because allocations need a held line and withdrawal is refused once money arrived.
- The number is `CLM-{yyyy}-{nnnn}`, with yyyy taken from `:today`:
  - `nnnn` = `coalesce(max(number_seq), 0) + 1` for (entity, year)
  - computed under `pg_advisory_xact_lock(hashtextextended('disputes.claim-number:' || entity_id, 0))`
  - the unique keys back it up
- `period_start` and `period_end` = min and max trigger date of the lines.

### 9.5 Evidence pack and CSV

The renderer is pure Java, deterministic, and does no I/O. Its inputs are the claim, its held lines, their exceptions,
the cited statement lines (`intake.v_statement_line` by `statement_line_ids`), the provider (`Parties`), the entity
and `digits`.

**Pack.** A print-styled bilingual HTML document:
- English and Arabic sections with `dir="rtl"` and `lang="ar"`
- an inline CSS print sheet, no external resources
- amounts formatted by `Money` with the currency code
- AWBs isolated with `<bdi>` so they keep left-to-right order inside Arabic text
- dates as `dd/MM/yyyy`
- digits Latin or Arabic-Indic per document. The digit choice applies to amounts, dates and counts, never to AWBs or
  references.
- line items with exposure, claimable, the cap note, the cited rows and their `fields`, the totals, and the contract
  clause (rule and window)
- all text HTML-escaped

**CSV.**
- UTF-8 with a BOM, CRLF line ends, RFC 4180 quoting
- columns: `Claim, Line, AWB, Exception type, Claimed, Currency, Source, Reference`, then the union of the `fields`
  names in first-seen order
- one CSV row per cited evidence row (a line without rows gets one row)
- amounts with Latin digits and a dot decimal separator
- injection safety: any cell whose first character is `= + - @`, TAB or CR is prefixed with `'` (so `-15.00`
  becomes `'-15.00`)
- the R1 tour test asserts that no cell starts with an unescaped `= + - @`

**When the documents exist.**
- In DRAFT, `GET evidence-pack` and `GET evidence.csv` render a preview on the fly. Nothing is stored. The pack
  carries the header "Draft - not sent".
- On submit, both are stored with `Documents.store` and become immutable:
  - kinds EVIDENCE_PACK and EVIDENCE_CSV
  - subject `claim`/`{claimId}`
  - subject keys `disputes:evidence-pack:{claimId}` and `disputes:evidence-csv:{claimId}`
  - file names `{number}-evidence.html` and `{number}-evidence.csv`
- After SUBMITTED, both GETs stream the stored bytes. `?digits=` on the pack re-renders the frozen data in the other
  digit set without storing it. The stored document is in the digit set chosen at submit, and it is the one that was
  sent.

**E-mail.** `Outbox.queueEmail(EmailMessage(entity, [recipient], subject, body, [csv, pack], "claim", claimId))`:
- the subject is `Claim {number} - {entity name} - {n} shipments`
- the body is English and Arabic: totals, response due date, reply instructions
- `email_document_id` = the returned document id

The recipient is `party.settings.claimsEmail`, else `party.email`, else 409 `provider_email_missing`.

### 9.6 Courier response files (`disputes.process-response`)

Intake publishes a COURIER_RESPONSE statement, and the handler reads its `intake.v_statement_line` rows. The mapping
is agreed with intake (O-2):

| Statement line column | Meaning |
|---|---|
| `awb_normalized` | AWB of the claimed line |
| `reference` | the provider's claim reference or ticket, used for `provider_reference` if empty |
| `amount_minor` | the accepted amount |
| `txn_date` | the decision date |
| `payload ->> 'decision'` | ACCEPTED, REJECTED or PARTIAL. When missing it is derived: 0 = REJECTED, = claimed = ACCEPTED, else PARTIAL. |
| `payload ->> 'reasonCode'` | for example `RTS-CONFIRMED` |
| `payload ->> 'claimNumber'` | optional; narrows the match |

Matching:
1. Find held, undecided lines of the statement counterparty's claims in states SUBMITTED, ACKNOWLEDGED, ESCALATED,
   RESPONDED or NEGOTIATING whose exception AWB normalizes equal. If a claim number is given, take that claim.
2. If several remain, prefer the one whose `claimed_minor` equals `payload.claimedMinor`, then the oldest claim.
3. No match, or an amount above the claimed amount: audit `claim.response_row_unmatched` with the line id and the
   reason, and leave the line for manual handling (O-1).

For a matched line:
- store the decision (source RESPONSE_FILE, `response_statement_id`, `response_line_id`) and move the exception to
  ACCEPTED, PARTIAL or REJECTED
- move the claim per section 7: an implicit acknowledgement, then RESPONDED
- auto-allocate any open recovery (9.7)
- evaluate 9.12

Statement revisions (intake re-issue) re-run the job. Lines that are already decided are skipped, so the first
decision stands (O-1 covers revisions while NEGOTIATING).

### 9.7 Recoveries, allocation and receivable keys

`POST /api/claims/{id}/recoveries` creates a recovery and its allocations atomically.

Claim state allowed:
- CREDIT_NOTE, STATEMENT_ADJUSTMENT, BANK_TRANSFER: RESPONDED or NEGOTIATING (a line must be decided)
- LUMP_SUM: SUBMITTED, ACKNOWLEDGED, ESCALATED, RESPONDED or NEGOTIATING

Amounts:
- `amountMinor = netMinor + vatMinor`, otherwise 422 `amount_mismatch`
- currency = the claim's

Allocations:
- **Explicit** (`allocations[]`): each targets a held line that is ACCEPTED or PARTIAL. Its amount must be <=
  `accepted - recovered` on that line (409 `over_recovery` otherwise). The DB re-checks against the claimable amount
  through MZ007. Σ must equal `amountMinor` (422 `amount_mismatch`).
- **Automatic** (no `allocations`): allowed only when `amountMinor` equals the outstanding accepted total Σ(`accepted
  - recovered`) over the held ACCEPTED/PARTIAL lines. Each line then gets exactly its outstanding amount. Otherwise
  409 `allocation_required` with `outstandingMinor`. This is SPEC's "auto-allocated only when equal to the accepted
  total".

The receivable key credited in the ledger:
- CREDIT_NOTE: `REMIT:{providerCode}:CN-{documentNumber}`
- other kinds: the given `receivableKey`, else `REMIT:{providerCode}:CLM-{claimNumber}`

STATEMENT_ADJUSTMENT should pass the remittance's own key so the adjustment line nets against it. Settlement and
banking clear these keys when the money arrives (O-7).

Allocations are inserted in exception-id order, so lock order is deterministic. Their VAT is split per 9.9.
`allocated_on = :today`.

After the inserts, in the same transaction:
- every exception whose held line is fully recovered (and PARTIAL with the refusal accepted) moves to RECOVERED
- `ClaimRecovered` is submitted
- 9.12 is evaluated

Response: 201 with `RecoveryDto`, the claim's new ETag, and `Location` = `/api/claims/{id}`.

### 9.8 Lump sum

1. Choose the weights:
   - if some held line has an outstanding accepted amount, the weights are those outstanding amounts
   - otherwise (nothing decided yet), every held undecided line weighs `claimed - recovered`
2. If `amountMinor` > Σ weights, return 409 `amount_mismatch` with `outstandingMinor`.
3. Compute `Allocation.largestRemainder(amountMinor, weights)` (platform-money). Ties break by line order.
4. Store `[{exceptionId, amountMinor, vatMinor}]` in `proposed_allocations`. Lines that get 0 are omitted.
5. Open approval `LUMP_SUM_ALLOCATION`:
   - `subjectId` = recovery id
   - `makerId` = current user
   - `amount` = Money(amount, currency)
   - `summary` "Lump sum {amount} for claim {number}"
   - `payload` = the proposal
6. The recovery is PENDING_APPROVAL. Audit `recovery.lump_sum_proposed`.

On approval (handler `onApproved`):
1. Lock the claim and re-check its state.
2. Decide every proposed line that is still undecided. Source LUMP_SUM: ACCEPTED when its share equals the claimed
   amount, PARTIAL when the share is between 0 and the claimed amount.
3. Insert the allocations. The recovery becomes ALLOCATED.
4. Submit `ClaimRecovered` and evaluate 9.12.

On rejection: the recovery becomes REJECTED. Audit `recovery.lump_sum_rejected`.

### 9.9 VAT split of an allocation

`vat = round_half_up(amount * exposure_vat / exposure)`. When the recovery states a `vatMinor`, the per-allocation VAT
is scaled so that Σ vat = the recovery's `vatMinor`. The last allocation in exception-id order absorbs the rounding.
COD and GOODS lines carry VAT 0.

### 9.10 Write-off

The request (`POST /api/exceptions/{id}/write-off-request`, or the expiry detector):
1. Compute `amount = exposure - recovered - written_off`. If it is not positive, return 409 `nothing_to_write_off`.
2. Store `write_off_prior_state = state`, the amount, the reason, the requester and `write_off_requested_on = :today`.
3. Open approval `WRITE_OFF` for Money(amount, currency):
   - maker: the current user, or the system user for the detector
   - summary: "Write off {amount} on {awb or evidence key}"
   - payload `{exceptionId, version}`

   The platform approval policy decides the levels: `writeoffs:approve`, plus `approvals:final` above 5,000.00 EGP.
4. Store `write_off_approval_id`. The response is 202 with `ExceptionDto` in state WRITE_OFF_REQUESTED.

The `WRITE_OFF` handler:
- `beforeDecision`: refuses when the exception is no longer WRITE_OFF_REQUESTED with this approval id
- `onApproved`: `written_off_minor += requested`, `written_off_on = :today`, state WRITTEN_OFF, `WriteOffApproved`
  submitted, then 9.12 for the claim that last held the exception
- `onRejected` (also used on cancel): restores `write_off_prior_state` and clears the request columns

### 9.11 Detectors (`disputes.detect`, as of `asOf`)

Each detector runs in its own transaction per entity, in this order.

1. **DELIVERED_NOT_REMITTED.**
   - Candidates: `ledger.v_open_item` rows with `account_system_key = 'CASH_AT_COURIER'`, `key_prefix = 'SHIPMENT'`
     and `balance_minor > 0`, joined to `commerce.v_shipment` on AWB where `delivered_on` is not null and
     `reference_only` is false.
   - Age is `platform_business_days_between(calendar, delivered_on, asOf)`. It must exceed `p90_bd` from
     `settlement.v_provider_lag` (its own fallback is the contract's expected lag) plus the contract's `grace_bd`.
   - The draft:
     - evidence key `DELIVERED_NOT_REMITTED:{providerCode}:{awb}`
     - exposure = the open balance
     - trigger = `delivered_on`
     - evidence rows: the courier status (delivered date) and the open item (opened on, balance)
   - Raised through 9.1.
   - R1: SW40319948, SW40319970 and SW40320058, 40-42 business days old at 2 Dec against 25+3.
2. **LOST_PARCEL.**
   - Shipments with `picked_up_on` set, no `delivered_on` or `returned_on`, and `platform_business_days_between(
     calendar, picked_up_on, asOf) > lost_after_bd`. That value comes from the contract when settlement adds it (O-8),
     default 15.
   - Exposure = the goods cost of the shipment from `commerce.v_shipment_line` (cost × quantity). If it is 0 the
     shipment is skipped.
   - Key `LOST_PARCEL:{providerCode}:{awb}`, trigger = `picked_up_on + lost_after_bd` business days, component GOODS.
3. **Expiry.** OPEN exceptions, and IN_CLAIM exceptions held by a DRAFT claim, with `deadline_date < asOf`. Each moves
   to EXPIRED and then to WRITE_OFF_REQUESTED (section 6).
4. **Escalation.** SUBMITTED and ACKNOWLEDGED claims with `response_due_on < asOf` and no decided line move to
   ESCALATED, and a reminder e-mail is queued (subject "Reminder: claim {number}").

The detectors never use `now()` or `current_date`. Dates come from `asOf`, which is the tenant's business date at
enqueue time.

### 9.12 Settlement and closing

This is evaluated after every decision, allocation, rejection acceptance and write-off on a claim.

- **SETTLED** when all of these hold:
  - the claim is RESPONDED or NEGOTIATING
  - every held line is decided
  - every ACCEPTED or PARTIAL line has `recovered >= accepted`
  - Σ accepted > 0, or every held exception is `closable()`

  Set `settled_on = :today`. In R1: two lines ACCEPTED and recovered by the credit note, one REJECTED; the claim is
  SETTLED.
- **CLOSED** when the claim is SETTLED and every held line is one of:
  - exception RECOVERED, WRITTEN_OFF or EXPIRED
  - REJECTED or PARTIAL with the refusal accepted (and, for PARTIAL, the accepted part recovered)

  Set `closed_on = :today`. In R1: the finance manager accepts the RTS-CONFIRMED rejection, and the claim is CLOSED.

Accepting a rejection does not write off the exception. It stays REJECTED with its residual open, and it can be
written off later through `write-off-request`.

## 10. Endpoints

Every endpoint:
- belongs to tag `Disputes`
- carries `@PreAuthorize(hasAuthority(...))` and `@Operation(summary)`
- returns amounts as `long *Minor` plus `currency`
- answers 404 `not_found` for ids outside the caller's tenant or entities (RLS hides them)

Common rules:
- Commands take `If-Match: "<version>"` of the aggregate they change (SPEC 2.4, PRODUCT 8.5):
  - a missing header gives 400
  - a stale version gives 412 `stale_version`
  - the success response carries the new `ETag`
  - GETs of one aggregate carry an `ETag`
- `POST /recoveries` is `@Idempotent`: `Idempotency-Key` is required, and a replay returns the first response.
- Contracts phase: every method body throws `Problems.notImplemented()`, which answers 501 `not_implemented`.

### 10.1 `GET /api/exceptions` (`disputes:read`)

- Filters: `state` (repeatable), `type` (repeatable), `providerPartyId`, `awb` (normalized match),
  `expiringWithinBusinessDays` (0-60; 9.3), `cursor`, `limit` (1-200, default 50).
- Order is `(deadline_date, id)`. The cursor is opaque base64url of the last `(deadline_date, id)`. Each response
  is a `CursorPage<ExceptionDto>`.
- The query reads the tables (not the views), joined to `Parties` for `providerCode`, with `claim_line` and `claim`
  for `claimId` and `claimNumber`. `businessDaysToDeadline`, `capped` and `liabilityCapMinor` are computed.

### 10.2 `POST /api/exceptions/{id}/dismiss` (`claims:manage`, If-Match)

- Body `{reason}`, 1-500 characters.
- OPEN becomes DISMISSED: `dismissed_by` = the user, `dismissed_on = :today`.
- Response 200 `ExceptionDto`.
- Errors: 409 `illegal_transition` (not OPEN), 412.

### 10.3 `POST /api/exceptions/{id}/write-off-request` (`writeoffs:request`, If-Match)

- Body `{reason}`.
- Follows 9.10. Response 202 `ExceptionDto`.
- Errors: 409 `illegal_transition`, 409 `nothing_to_write_off`, 409 `approval_pending` (an approval is already open),
  412.

### 10.4 `POST /api/claims` (`claims:manage`)

- Body `{exceptionIds[1..200], note}`.
- Locks the exceptions in id order. Every one must be:
  - visible
  - OPEN
  - in the same entity, provider and currency
  - within its deadline
  - not held
  - `claimable - recovered > 0`

  Otherwise: 409 `claim_lines_invalid` with `invalid[{exceptionId, reason}]`. The reasons are NOT_FOUND, NOT_OPEN,
  MIXED_ENTITY, MIXED_PROVIDER, MIXED_CURRENCY, DEADLINE_PASSED, NOTHING_TO_CLAIM.
- Inserts the claim (9.4) and its lines, and moves the exceptions to IN_CLAIM.
- Response 201 `ClaimDto`, with `Location` and `ETag "0"`.
- No Idempotency-Key: a replay fails with `claim_lines_invalid` (NOT_OPEN), because the first request already holds
  the exceptions.

### 10.5 `GET /api/claims` (`disputes:read`)

- Filters `state` (repeatable), `providerPartyId`. Pages `page` and `size` (default 50, max 200).
- Order `created_on desc, number desc`. Returns `PageResponse<ClaimSummaryDto>`, with totals from `v_claim`.

### 10.6 `GET /api/claims/{id}` (`disputes:read`)

- Returns `ClaimDto` with lines (held and released, in line order) and recoveries with their allocations and
  proposals.
- `ETag` = version.

### 10.7 `POST /api/claims/{id}/submit` (`claims:manage`, If-Match)

- Optional body `{digits}`, default LATIN. The UI offers ARABIC_INDIC for providers that write Arabic-Indic digits.
- Follows 9.5 and section 7. Response 200 `ClaimDto`.
- Errors: 409 `illegal_transition`, 409 `claim_lines_invalid` (a deadline passed), 409 `provider_email_missing`, 412.

### 10.8 `POST /api/claims/{id}/acknowledge` (`claims:manage`, If-Match)

- Body `{acknowledgedOn, providerReference}`. The date must lie between `submitted_on` and `:today` (422
  `invalid_date` otherwise).
- Response 200 `ClaimDto`.

### 10.9 `POST /api/claims/{id}/recoveries` (`claims:manage`, If-Match on the claim, Idempotency-Key)

- Body `RecordRecoveryRequest`. Follows 9.7 and 9.8.
- Response 201 `RecoveryDto` (202 for LUMP_SUM, which waits for approval).
- Errors:
  - 409 `illegal_transition`
  - 409 `allocation_required`
  - 409 `over_recovery` (MZ007)
  - 409 `allocation_exceeds_open_amount` (MZ009)
  - 409 `duplicate_document` (`recovery_document_idx`)
  - 422 `amount_mismatch`
  - 412

### 10.10 `POST /api/claims/{id}/lines/{exceptionId}/accept-rejection` (`claims:accept-rejection`, If-Match on the claim)

- Optional body `{note}`.
- The line must be held and REJECTED or PARTIAL, with the refusal not yet accepted (409 `illegal_transition`).
- Sets `rejection_accepted_by` and `rejection_accepted_on = :today`. A PARTIAL line that is fully recovered moves to
  RECOVERED. Then 9.12 runs.
- Response 200 `ClaimDto`.
- The step-up rule of the approval policy does not apply: this is a direct command guarded by its own permission
  (finance manager).

### 10.11 `GET /api/claims/{id}/evidence-pack` (`disputes:read`)

- Returns `text/html; charset=UTF-8`, with `Content-Disposition: inline` and the `ETag` of the stored document.
- `?digits=LATIN|ARABIC_INDIC` (9.5). A DRAFT gets a preview.
- No `produces` is declared, so problems still render as `application/problem+json`.

### 10.12 `GET /api/claims/{id}/evidence.csv` (`disputes:read`)

- Returns `text/csv; charset=UTF-8` with `Content-Disposition: attachment; filename="{number}-evidence.csv"`.
- A DRAFT gets a preview.

## 11. Handlers and listeners (build phase)

| Bean | Interface | Does |
|---|---|---|
| `RaiseExceptionsJob` | `JobHandler` (`disputes.raise-exceptions`) | 9.1 |
| `ProcessResponseJob` | `JobHandler` (`disputes.process-response`) | 9.6 |
| `DetectJob` | `JobHandler` (`disputes.detect`) | 9.11 |
| `DisputesClockListener` | `ClockAdvanceListener` | `onAdvanced(tenant, from, to)`: `enqueueOnce(DETECT, detect:{to}, Detect(to))` |
| `WriteOffApprovalHandler` | `ApprovalSubjectHandler` (`WRITE_OFF`) | 9.10 |
| `LumpSumApprovalHandler` | `ApprovalSubjectHandler` (`LUMP_SUM_ALLOCATION`) | 9.8 |

Approval payloads carry the subject's version. `beforeDecision` refuses a decision on a subject that changed, with 409
`stale_subject`.

## 12. Audit actions

| Entity type | Actions |
|---|---|
| `exception` | `exception.raised`, `exception.claimed`, `exception.released`, `exception.dismissed`, `exception.expired`, `exception.decided`, `exception.recovered`, `exception.write_off_requested`, `exception.written_off`, `exception.write_off_rejected` |
| `claim` | `claim.created`, `claim.submitted`, `claim.acknowledged`, `claim.responded`, `claim.negotiating`, `claim.escalated`, `claim.settled`, `claim.closed`, `claim.withdrawn`, `claim.rejection_accepted`, `claim.line_removed`, `claim.response_row_unmatched` |
| `recovery` | `recovery.recorded`, `recovery.allocated`, `recovery.lump_sum_proposed`, `recovery.lump_sum_rejected` |

What each event carries:
- `summary`: an English sentence with the business facts
- `data`: `{from, to, reason?, amounts, ids}`
- actor: the user, `system` for jobs, or the approver in approval handlers

## 13. Problems

| Status | Code | When |
|---|---|---|
| 400 | `validation_failed`, missing header | bean validation, missing If-Match, missing Idempotency-Key |
| 404 | `not_found` | id not visible |
| 409 | `illegal_transition` | transition not in sections 6-8 (`from`, `to`) |
| 409 | `claim_lines_invalid` | 10.4 and 10.7 (`invalid[]`) |
| 409 | `provider_email_missing` | 9.5 |
| 409 | `allocation_required` | 9.7 (`outstandingMinor`) |
| 409 | `over_recovery` | MZ007 or `exception_item_recovered_check` (`exceptionId` or `constraint`) |
| 409 | `allocation_exceeds_open_amount` | MZ009 |
| 409 | `duplicate_document` | same provider, kind and document number |
| 409 | `nothing_to_write_off` | 9.10 |
| 409 | `component_not_postable` | a GOODS recovery or write-off before the ledger rule exists (O-3) |
| 409 | `approval_pending` | a write-off or lump sum awaits approval |
| 409 | `stale_subject` | approval decided on a changed subject |
| 412 | `stale_version` | If-Match mismatch |
| 422 | `amount_mismatch`, `invalid_date` | 9.7, 9.8, 10.8 |
| 501 | `not_implemented` | contracts phase only |

## 14. Edge cases

**Raising**
- The same evidence key raised twice, also in different jobs or after a DISMISSED, changes nothing.
- An evidence key that differs only in case is a different key. Producers upper-case provider codes.
- A draft without a provider contract gets the defaults (9.1). `contract_id` stays null, and the UI shows "no
  contract".
- A contract change after raising never moves claimable amounts or deadlines (snapshot). A new contract version
  applies to new exceptions only.

**Response files**
- A response amount above the claimed amount is unmatched (9.6). A PARTIAL row with accepted = claimed becomes
  ACCEPTED.

**Recoveries and allocations**
- A credit note for less than the accepted total, without allocations: 409 `allocation_required`. The user splits it
  explicitly, or records it as a LUMP_SUM.
- Two users recording the same credit note: the claim's If-Match serializes them, `recovery_document_idx` rejects
  the second, and the Idempotency-Key makes a replay safe.
- Allocation racing a write-off of the same exception: both lock the exception row. MZ007 also guards `recovered +
  written_off <= exposure`.

**Expiry and the clock**
- Expiry on a weekend or holiday deadline: deadlines are always business days (`platform_add_business_days`).
  `expired_on` is the next business day.
- The clock advances by many days at once: one detect job with `asOf = to`. The dates recorded are the computed
  business dates (`expired_on`, `escalated_on`), not `asOf`.

**Claim lifecycle**
- A withdrawn claim that still holds lines is impossible. Withdrawal releases all lines, and the exceptions return
  to OPEN with their original deadline, so they may expire on the next detect.
- A sandbox clone copies claims and recoveries. `recovered_minor` and `allocated_minor` are rebuilt by replaying the
  allocations through the trigger (V72), so the clone satisfies every invariant.

**Multi-tenancy and documents**
- Entity scoping: a user scoped to entity A never sees B's exceptions, claims or documents (restrictive RLS on all
  five tables and on `document`).
- Arabic-Indic digits in the response file: intake normalizes them before the job reads `v_statement_line`.

## 15. Test plan

### 15.1 Contract (this phase, green)

`DisputesContractIT` (42 tests):
- Flyway V70-V72 applied
- the five tables exist; the views carry `tenant_id, entity_id` + the SPEC columns in order
- types: `*_minor` bigint, `*_on`/`*_date` date
- views are `security_invoker`
- every table has FORCE RLS, `tenant_isolation`, a restrictive `entity_scope` on `platform_entity_scope()`,
  `entity_id not null`, and no other permissive policy
- privileges: no DELETE or TRUNCATE, no table-wide UPDATE, the column UPDATE whitelist, no UPDATE on allocations,
  views read-only
- clone steps 7000-7400 registered in foreign-key order
- running totals:
  - allocations add up to the claimable amount
  - an over-allocation raises MZ007, mapped to `over_recovery` with `exceptionId`
  - a recovery over-allocation raises MZ009
  - the app role cannot update totals or delete allocations (42501)
  - the constraint backstop maps to `over_recovery`
  - one claim holds an exception at a time, and it can be re-claimed after withdrawal
  - another tenant sees nothing
- clone:
  - the seed tenant's disputes counts match its clone's
  - a fixture seed with all five tables (R1 tour shape) clones with remapped ids, statement line ids, document ids
    and lump-sum proposals; rebuilt totals; equal counts; and nothing left after `platform_delete_tenant`
- endpoints:
  - each of the 12 answers 501 `not_implemented` with its permission and 403 without it
  - a missing If-Match gives 400
  - `/api/openapi` describes all 12 under the `Disputes` tag

`DisputesApiTest` (10) and `DisputesPermissionsTest` (1) cover the record validation, JSON round trips of the job
payloads, the event keys and the permission wire strings.

Cross-checks run in the lane against the disputes migrations: `ModularityTests`, `RowLevelSecurityIT`,
`TenantCloneIT`, `OpenApiIT` (all green).

### 15.2 Unit (build phase)

- `ClaimableCalculatorTest`: every rule in 9.2, missing evidence, unknown rule.
- `EvidenceCsvTest`:
  - injection prefixes for `= + - @ \t \r`
  - quotes, commas and CRLF inside cells
  - BOM, column union order
  - Arabic text survives
- `EvidencePackRendererTest`:
  - golden HTML for one claim in LATIN and ARABIC_INDIC
  - AWBs never converted
  - HTML escaping of hostile `fields`
  - byte-identical output for the same input
- `LumpSumTest`: largest remainder over accepted versus undecided lines, ties, an amount above the outstanding total.
- `VatSplitTest`: half-up rounding, the last line absorbs the difference.
- `ResponseRowMatcherTest`: by AWB, claim number, claimed amount; unmatched reasons.

### 15.3 State machines (one test each, replaying the R1 tour transitions, PRODUCT 4.3)

**`ClaimStateMachineTest`** (pure, no DB) replays steps 10-12. This is the domain state machine with guards and audit
calls captured:
- Step 10:
  1. create from the three Swift DNR exceptions (claimable 906.00, 777.00, 2,000.00 capped from 2,632.00): DRAFT, and
     the exceptions are IN_CLAIM
  2. submit: SUBMITTED, with the documents and the e-mail
  3. acknowledge on 2026-12-02 with reference: ACKNOWLEDGED
- Step 11:
  1. the response decides two ACCEPTED and one REJECTED `RTS-CONFIRMED`: RESPONDED, exceptions ACCEPTED, ACCEPTED,
     REJECTED
  2. the credit note of 1,683.00 without allocations auto-allocates 906.00 + 777.00: two exceptions RECOVERED, the
     claim SETTLED
  3. accept the rejection: CLOSED
- Step 12:
  1. detect as of 2026-12-16: the Nile FEE_OVERCHARGE (OPEN, deadline 2026-12-06) becomes EXPIRED (`expired_on`
     2026-12-07), then WRITE_OFF_REQUESTED with prior state EXPIRED, amount 17.10, maker the system user
  2. approval approved: WRITTEN_OFF, `WriteOffApproved` 1,710 FEE DELIVERY
- It also asserts every illegal transition from each visited state returns `illegal_transition`, and that each legal
  one emitted exactly one audit action from section 12.

**`ExceptionStateMachineTest`** covers the exception table of section 6 in the same style. It adds DISMISSED, the
re-claim after a withdrawal, and the write-off rejection returning to the prior state.

### 15.4 Integration (build phase)

- `DisputesFlowIT`: the step 10-12 replay over HTTP (MockMvc). It checks:
  - ETags and If-Match
  - idempotent recovery replay
  - stored documents (kinds, subject keys)
  - the outbox e-mail with the attachments
  - the events in the event table with their keys
  - audit rows per transition
  - `v_claim` and `v_exception` totals
- `RaiseExceptionsJobIT`: dedupe, contract snapshot, default terms, deadline math on the Egyptian calendar.
- `DetectJobIT`: DNR thresholds with P90 and the contract fallback, LOST_PARCEL, expiry only for OPEN or DRAFT-held
  exceptions, escalation and the reminder, `ClockAdvanceListener` enqueue dedupe.
- `ProcessResponseJobIT`: matching, the implicit acknowledgement, unmatched rows audited, re-run idempotence.
- `DisputesEntityScopeIT`: a user scoped to one entity gets 404 on another entity's claim, documents and CSV.

## 16. Decisions

1. `claim_line` exists (3.3). An exception is held by at most one claim, enforced by a partial unique index.
2. The over-recovery guard is an AFTER INSERT trigger with row locks (MZ007, MZ009) plus a CHECK backstop. The
   totals are not updatable by the app role. `recovery_allocation` is append-only. A wrong allocation is corrected
   by a counter-document, not by deleting (R1 has no reversal; O-9).
3. The claim window is a filing deadline: IN_CLAIM exceptions expire only while their claim is DRAFT (section 6).
4. Expiry moves EXPIRED straight to WRITE_OFF_REQUESTED with the system user as maker. `expired_on` is kept.
5. Component and VAT are derived from evidence (`feeType`, `vatMinor`), not added to `ExceptionDraft`, whose
   signature SPEC fixes. GOODS is an addition for LOST_PARCEL.
6. Liability rules are resolved per type with `DEFAULT`, and snapshotted.
7. The receivable keys are those in 9.7.
8. If-Match is required on all six commands that change an existing claim or exception. `POST /api/claims` has
   none, since it creates a new aggregate. Only `recoveries` takes an Idempotency-Key (outside documents).
9. `GET /api/exceptions` is cursor-paged (large). `GET /api/claims` uses PageResponse (small, SPEC 2.8).
10. The evidence documents are stored at submit. DRAFT previews are not stored. Digits are per document and never
    touch AWBs or references.
11. An answer to a SUBMITTED claim implies an acknowledgement.
12. Settlement needs Σ accepted > 0 or all lines closable. Closing needs every line resolved (9.12). Accepting a
    rejection does not write off.
13. No `ExceptionSink` bean: producers use the job (5.1).
14. Write-off is a request (202) through platform approvals; disputes never decides levels.
15. Claim numbers are `CLM-{yyyy}-{nnnn}` per entity and year, under an advisory lock.
16. Clone steps live in `public` (the clone runner calls `%I` with search_path public). The trigger rebuilds the totals
    in the clone.

### 16.1 Build-phase decisions

17. **Informational exceptions (V73).** `ExceptionDraft.exposureMinor >= 0` (was `> 0`) and
    `exception_item_exposure_check` allows 0: settlement and banking raise UNKNOWN_SHIPMENT, WEIGHT_BAND_DISPUTE,
    STATEMENT_DOES_NOT_FOOT, STATEMENT_GAP and SHORT_REMITTANCE with nothing at stake. Such an exception has claimable 0,
    never expires, never shows in the expiring queue, cannot be claimed (NOTHING_TO_CLAIM) and is dismissed once handled.
18. **DNR includes reference-only shipments.** 9.11 said `reference_only` is false; the planted DNR parcels are backfilled
    orders (reference-only), so the detector reads every shipment with an open `SHIPMENT:{awb}` item on
    CASH_AT_COURIER (`v_shipment.open_item_key = v_open_item.item_key`). The threshold is `v_provider_lag.threshold_bd`,
    else the contract's `expected_lag_bd + grace_bd`; with neither the provider is skipped. Provider = the shipment's
    provider, else the open item's party. Evidence rows: COURIER_STATUS and OPEN_ITEM.
19. **LOST_PARCEL** reads `picked_up_on` set, no delivery or return, status not CANCELLED/DELIVERED/RETURNED, older than
    15 business days (O-8); exposure = Σ over OUT lines of `cost_minor`, else `unit_cost_minor × qty`, else the
    `v_product_cost` in force on the pick-up date × qty. GOODS recoveries and write-offs answer 409
    `component_not_postable` until the ledger rule exists (O-3); expiry of a GOODS exception does not propose a write-off.
20. **Calendars.** An exception uses the calendar of the contract in force on its trigger date (else on the business
    date, else the entity calendar). A claim's response clock uses the contract in force on the submission date (default
    10 business days) and its calendar; escalation (`escalated_on = response_due_on + 1 BD`) uses the calendar of its
    first line.
21. **Expiry and the write-off proposal** run in one transaction per entity: the line of a DRAFT claim is released
    (`REMOVED`, audit `claim.line_removed`), the exception becomes EXPIRED (`expired_on = deadline + 1 BD`) and then
    WRITE_OFF_REQUESTED through `Approvals.openForReview` with the system user as maker (never auto-approved), for
    exposure − recovered − written off. Without an active WRITE_OFF policy it stays EXPIRED (logged) so the job never
    fails; disputes checks the policy and a pending request before calling Approvals, because a refused open marks the
    transaction rollback-only.
22. **User write-off requests** use `Approvals.open` (an auto-approval under a ceiling writes off at once). An ACCEPTED
    exception may be written off only once its claim is SETTLED or CLOSED. Approval handlers accept a null
    `write_off_approval_id` (auto-approval runs `onApproved` inside `open`). `beforeDecision` answers 409
    `stale_subject` when the exception left WRITE_OFF_REQUESTED or waits for another request; a lump-sum approval is
    refused the same way when its claim left the sent states.
23. **Response files.** Rows are read from `intake.v_statement_line` of the published COURIER_RESPONSE statement:
    `awb_normalized`, `amount_minor` (accepted), `txn_date` (response date), `reference` (ticket),
    `payload.reasonCode|claimNumber|claimedMinor`. The decision follows the accepted amount (0 = REJECTED, = claimed =
    ACCEPTED, between = PARTIAL). A row already applied (same `response_line_id`) is skipped, so re-runs change nothing.
    The ticket becomes the claim's `provider_reference` when none is recorded. Unmatched rows are audited
    (`claim.response_row_unmatched` on the statement).
24. **Manual decision endpoint (additive, O-1).** `POST /api/claims/{id}/lines/{exceptionId}/decision`
    (`claims:manage`, If-Match) with `{acceptedMinor, reasonCode?, decidedOn?}` for providers that answer by e-mail.
25. **If-Match** is declared `required = false` and checked by `Problems.ifMatchVersion`: a missing header answers 428
    `if_match_required` (cross-lane rule), not 400.
26. **Recoveries.** `POST /recoveries` answers `RecoveryDto` (201; 202 PENDING_APPROVAL for a LUMP_SUM) with
    `Location` = the claim and `ETag` = the claim's new version. Explicit allocations go only to ACCEPTED or PARTIAL
    lines and never above `accepted - recovered`; their sum must equal the amount (422 `amount_mismatch`, 9.7). An
    earlier build let the sum fall below the amount; the one `ClaimRecovered` event then posted only the allocated part
    and the rest of the provider's money never reached the books (fixer finding M1). The lump sum is shared over the outstanding accepted amounts when any line is accepted, else over the
    claimed amounts of the undecided lines; approval decides the undecided lines PARTIAL (or ACCEPTED) at their share.
    Without an active LUMP_SUM_ALLOCATION policy the lump sum answers 409 `approval_policy_missing`.
27. **Evidence documents** are stored at submission (`disputes:evidence-pack:{claimId}`, `disputes:evidence-csv:{claimId}`)
    and the e-mail attaches the CSV and the pack. Once stored, `?digits` is ignored and the stored bytes are served with
    `ETag` = the document id. The e-mail body is bilingual.
28. **Expiring queue** (`expiringWithinBusinessDays=N`): exposure > 0, OPEN or IN_CLAIM held by a DRAFT claim,
    `today <= deadline <= add_bd(today, N)`. `businessDaysToDeadline` is negative once the deadline passed.
29. **`GET /api/exceptions?statementId=`** (additive filter) and **`ClaimLineDto.claimableMinor`** (additive field, the
    exception's claimable amount) serve the R1 tour.
. **COD write-offs follow the live cash-at-courier item** (fixer finding M2). A COD exception with an AWB can write off
    at most what is still open on `SHIPMENT:{awb}` (`writableMinor` = min(residual, open balance)): the request, the
    approval (capped again when it is decided; nothing left = handled like a rejection) and the expiry proposal. At
    expiry an OPEN `DELIVERED_NOT_REMITTED` whose item the courier has meanwhile cleared is DISMISSED by `rule` ("Remitted
    by the courier after the exception was raised", audit `exception.dismissed`) instead of proposing a write-off. The
    write-off rule also sends any excess to SUSPENSE (overflow), so a race cannot FAIL the event. COD exceptions without
    an AWB (banking short remittances) keep the residual (pre-existing; their item key is not a shipment).
32. **Exceptions store the normalized AWB** (fixer finding M4): detectors read `awb_normalized` and the insert applies
    `commerce.fn_normalize_awb`, so an exception's AWB is the ledger's `SHIPMENT:` key and the write-off and recovery
    events credit the right item.
33. **FEE allocations carry `feeDate`** (fixer finding M5): the trigger date of the fee they recover, so the VAT refund
    credits `FEEINV:{provider}:{feeDate|yyyy-MM}`, the month whose invoice is corrected, not the recovery's month.

### 16.2 Seed hooks

`app.mizan.disputes.DisputesSeedApi` (public API, implemented by `internal.DisputesSeedService`) lets the demo seed and
test fixtures run the jobs synchronously. The caller binds the tenant and the entities (`EntityScope.runWithAll` or
`TestTenants.asSystem`):

| Method | Does |
|---|---|
| `int raise(List<ExceptionDraft> drafts)` | 9.1 for each draft, in order; returns the number raised (duplicates by evidence key change nothing) |
| `DetectSummary detect(LocalDate asOf)` | 9.11 for every entity in scope; returns `{raised, expired, writeOffsProposed, escalated}` |

The seed of the R1 tour raises the settlement-side exceptions through settlement (or `raise`), then calls
`detect(2026-12-02)` once the ledger holds the opening CASH_AT_COURIER items, which raises the Swift DNR trio
(40-42 business days against 25 + 3). Claims, submissions and decisions are user steps of the tour and are not seeded.

**D-TOUR-1 (integration phase, 2026-12-16): detection after raising.** The disputes.raise-exceptions handler enqueues
`disputes.detect` for the business date (`enqueueOnce`, key `detect:<date>`) when it raised at least one new exception
on an entity whose go-live is POSTED. The seed keeps go-live IMPORTED, so the opening CASH_AT_COURIER items (and with
them the Swift DNR trio) exist only after tour step 2; but running the detectors at the go-live itself would flag every
October parcel that Swift's October statement (step 5) has not remitted yet (119 in a measured run). Nile's statement in
step 6 raises its three planted exceptions after Swift's October remittance has cleared its parcels, so the detection it
wakes raises exactly the trio (SW40320533, added by rev2, is 24 BD old, under the 28 BD threshold). Before go-live
(the seed build) nothing is enqueued, so a half-imported statement history never raises a false DELIVERED_NOT_REMITTED;
the seed builder runs `detect` itself once every statement is in.

## 17. Open items and needs from other lanes

- **O-1 (disputes, R2).** SPEC 5.7 lists 12 endpoints, without:
  - withdraw a claim
  - remove a line from a DRAFT
  - decide a line manually (no response file)
  - mark NEGOTIATING
  - assign an owner

  The domain supports them (sections 6-8). Add the endpoints additively when a screen needs them.
- **O-2 (intake).** The COURIER_RESPONSE mapping to `v_statement_line` (9.6): `amount_minor` is the accepted amount,
  plus `payload.decision`, `payload.reasonCode`, `payload.claimNumber` and `payload.claimedMinor`.
- **O-3 (ledger).** A posting rule for `component = GOODS` in `ClaimRecovered` and `WriteOffApproved` (LOST_PARCEL).
  Until it exists, the build phase refuses GOODS recoveries with 409 `component_not_postable`.
- **O-4 (ledger, settlement).** SPEC 4.3 has an inconsistency for fees. A fee recovery credits COURIER_FEES +
  INPUT_VAT_PENDING, but a fee write-off credits "the fee receivable key". Settlement must say whether it posts fee
  overcharges to a receivable, and under which key. Disputes can add `receivableKey` to `WriteOffApproved`
  additively.
- **O-5 (settlement).** The shape of the VALUE_PLUS_SHIPPING and FLAT_CAP_BY_WEIGHT rule objects (bands) in
  `liability_rule`.
- **O-6 (disputes).** Writing off the capped residual of a RECOVERED exception needs a guard extension.
- **O-7 (settlement, banking).** Clear `REMIT:{code}:CN-{number}` and `REMIT:{code}:CLM-{number}` when the provider
  nets the credit note in a remittance or pays by transfer.
- **O-8 (settlement).** An optional `lost_after_bd` in `v_contract_terms`. Default 15.
- **O-9 (disputes, R2).** Recovery reversal (a counter-allocation document) if couriers cancel credit notes.
- **O-10 (platform).** The `@Idempotent` and If-Match interceptor; real Approvals, Documents and Outbox (501
  placeholders today); a system-user lookup helper; a shared CSV-injection escaper in platform-text.
