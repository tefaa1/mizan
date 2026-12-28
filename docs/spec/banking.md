# Banking, cash and reconciliation (`app.mizan.banking`)

Lane C (banking). PRODUCT module 6 and 4.2, SPEC 5.6. Migration `V60__banking.sql` (V61-V69 reserved), web
`features/banking`. This file is the internal design: the build phase implements exactly this, and records any
deviation in section 19.

**Status (R1 build):** schema, views, guards and clone steps (V60, no new migration); the matching engine
(`app.mizan.banking.matching`); `banking.process-statement` and `banking.auto-match` job handlers; categorization by
versioned rules; manual proposals, the leased review queue, the MATCH approval handler and reversal; the candidate
finder; the reconciliation statement; the `matching` SSE topic; every REST endpoint body; the seed hook
`BankingSeedApi`. Tests: unit (subset-sum vs brute force, ambiguity, budget at the cap, spike d artifact, the engine
on the generator's PCB statement, rules, tour transitions) and ITs (`BankingContractIT`, `BankingFlowIT`).

## 1. Scope

| Release | In scope |
|---|---|
| R1 | BANK money accounts (created by the seed through `MoneyAccounts`), BANK statements (PCB XLSX, DTB MT940, parsed by intake), balance continuity, versioned bank rules (categorize), the ordered matching engine with auto-approval, the leased review queue, manual proposals (maker-checker), reversal, the reconciliation statement, SSE topic `matching` |
| R2 | CASH_BOX, WALLET and CARD accounts; money-account create/close endpoints; manual categorization endpoint; cash counts as CASH_COUNT statements; card statements; RECONCILED set at period close (R2b) |
| R3 | AI suggestions (actor AI, strategy AI_SUGGESTION) behind `app.ai.mode` |

## 2. Dependencies (SPEC 4.1)

Banking reads only views and functions of other modules and writes to them only through jobs, `BusinessEvents.submit`
and platform SPIs.

| Reads | For |
|---|---|
| `intake.v_statement`, `intake.v_statement_line` | process-statement (snapshot of the lines), reconciliation bank balance, statement keys of REMIT items |
| `ledger.v_open_item` | candidates, availability, manual allocations |
| `ledger.v_account` | the money account's ledger account (system key BANK, postable) |
| `ledger.v_business_event` | whether `BankLineMatched:{id}` is POSTED (reservations, reversal guard, reconciliation) |
| `ledger.fn_account_balances(entity, as_of)`, `ledger.v_posting`, `ledger.v_journal` | reconciliation statement |
| `settlement.v_contract_terms` | tolerance (`tolerance_minor`, `tolerance_bp`), `expected_lag_bd`, `grace_bd` per provider party at a date |
| `public.party`, `app_user`, `legal_entity` (mode, calendar), `platform_add_business_days`, `platform_business_days_between`, `platform_entity_calendar` | names, users, Finance-ops mode, business-day windows |

| Writes (indirect) | How |
|---|---|
| Journals | `BusinessEvents.submit`: `BankLineMatched`, `BankMatchReversed`, `BankLineCategorized` (SPEC 4.3) |
| Statement states | job `intake.transition-statement` (section 6.4) |
| Exceptions | job `disputes.raise-exceptions` with `STATEMENT_GAP` and `SHORT_REMITTANCE` drafts |
| Approvals | `Approvals.open/cancel`, subject type `MATCH`, handled by `MatchApprovalHandler` |
| Audit, SSE | `AuditLog`, `EventHub` (topic `matching`) |

Called by: intake (enqueues `banking.process-statement` for kind BANK), disputes and reporting (read `banking.v_*`), the
seed builder (Java API: `MoneyAccounts`, `BankRules`, `Matching`).

## 3. Data model (V60)

All tables: `tenant_id` (FK tenant, on delete cascade, FORCE RLS `tenant_isolation`), `entity_id` (FK legal_entity,
RESTRICTIVE `entity_scope`), `created_at` real time. Amounts are `bigint` minor units with a currency. Ids of other
modules (ledger accounts, intake statements and lines, open items) have no foreign key (SPEC 4.1). Column comments in
V60 are the field reference; this section gives the rules.

### 3.1 `banking.money_account`
`code` (unique per entity, `^[A-Z0-9][A-Z0-9_-]{0,31}$`), `kind` BANK/CASH_BOX/WALLET/CARD, `name`, `bank_party_id`
(party of kind BANK, required for BANK), `bank_name`, `currency`, `iban_last4`, `account_ref` (account id printed on
statements, unique per entity), `ledger_account_id`, `opening_balance_minor` + `opening_date` (go-live balance),
`state` ACTIVE/CLOSED, continuity columns `last_statement_id`, `last_statement_end_date`, `last_closing_balance_minor`
(all three or none), `statement_gap_minor`, `version`. Guard: entity, kind and currency never change (MZ008).
Grants: select, insert, update.

### 3.2 `banking.bank_rule`
One row per rule version: `code` + `rule_version` unique per entity; `state` DRAFT/ACTIVE/SUPERSEDED/RETIRED (one
ACTIVE per code, partial unique index); `priority` 0-10000 (lower first, ties by code); conditions `money_account_id`
(null = all), `direction` IN/OUT/ANY, `narration_any text[]` (normalized tokens), `reference_prefix`,
`amount_min_minor`/`amount_max_minor` (absolute amount); action `category` BANK_CHARGES/OWN_TRANSFER/SYSTEM_OF_RECORD
with `transfer_reference_prefix` (required iff OWN_TRANSFER); `created_by`, `activated_by/at`, `superseded_at`. Checks:
at least one of tokens or prefix; min <= max; activation columns consistent with state. Guard: the definition is
immutable (MZ008: create a new version), transitions DRAFT->ACTIVE->SUPERSEDED|RETIRED only. Grants: select, insert,
update.

### 3.3 `banking.match_group`
A proposal (or approved match) of 1..n bank lines of one account against 1..n open items. Columns: `money_account_id`,
`state`, `actor_kind` RULE/HUMAN/AI, `strategy` (EXACT_REFERENCE, NORMALIZED_REFERENCE, AMOUNT_DATE, SUBSET_SUM,
FEE_NETTED, MANUAL, AI_SUGGESTION), `rule_version` (`match-engine/1` for RULE, the model for AI, null for HUMAN),
`ambiguous`, `search_complete`, `alternatives` (jsonb array), `currency`, `amount_minor` (signed sum of lines),
`allocated_minor`, `difference_minor` (= amount - allocated), `difference_account_key` (BANK_CHARGES if < 0, SUSPENSE
if > 0, null if 0), `tolerance_minor`, `value_date` (latest line value date = journal document date), `evidence`
(jsonb object), `signature` (sha256 hex), `note`, `proposed_by` (null for RULE), `proposed_at`, `approval_request_id`
(FK approval_request, unique), `approved_by/at`, `rejected_by/at/rejection_reason`, `reversed_by/at/reversal_reason`,
lease `claimed_by` + `claim_expires_at`, `version`.

Checks: `match_group_no_self_approval` (approved_by <> proposed_by); difference arithmetic and account; actor
consistency (RULE <=> proposed_by null; HUMAN <=> MANUAL <=> rule_version null; AI <=> AI_SUGGESTION); ambiguous =>
RULE, no approval request, PROPOSED or REJECTED; lease both-or-none and only while PROPOSED; decision columns consistent
with state (approved_by may be null only for an auto-approved RULE group). Guard (BEFORE UPDATE): proposal columns
immutable, each decision written once (MZ008), transitions PROPOSED->APPROVED|REJECTED, APPROVED->REVERSED (23514
`match_group_transition_check`). Indexes: review queue `(entity_id, proposed_at, id) where PROPOSED and not
ambiguous`, `(money_account_id, state)`, signature of REJECTED/REVERSED groups, `claimed_by`. Grants: select, insert,
update.

### 3.4 `banking.bank_line`
Snapshot of one BANK statement line plus its working state: `money_account_id`, `statement_id`, `statement_line_id`
(unique per tenant: process-statement is idempotent), `line_no`, `booking_date`, `value_date`, `amount_minor` (signed,
+ = money in, never 0), `currency`, `narration` (canonicalized), `narration_normalized` (GIN trigram index),
`reference`, `reference_normalized`, `bank_reference`, `transaction_code`; state `state`, `category`,
`category_reference` (OWN_TRANSFER), `bank_rule_id` + `bank_rule_version` or `categorized_by`, `categorized_at`,
`match_group_id` (the live group holding it), `auto_match_at` (engine marker), `version`.

Checks: CATEGORIZED <=> category; categorization by a rule or a user; OWN_TRANSFER needs its reference;
PROPOSED/MATCHED/RECONCILED <=> match_group_id. Guard: snapshot columns immutable and CATEGORIZED final (MZ008);
transitions of section 4.1 only (23514 `bank_line_transition_check`). No lease columns (decision D2). Grants: select,
insert, update.

### 3.5 `banking.match_item` (append-only)
`match_group_id`, `side` BANK_LINE (bank_line_id, amount = the full line amount) or OPEN_ITEM (`open_item_key`,
`account_key` = ledger system key, `open_item_id` informational, `party_id`, `amount_minor` = the allocation, signed
like the bank amount). Unique per group: a line once, an (account, key) once. Grants: select, insert (no update, no
delete).

### 3.6 Deferred guards
`banking.assert_match_group(id)` runs at commit (constraint triggers `match_group_balance` on match_group insert/state
update, `match_item_balance` on match_item insert, `bank_line_match_consistency` on bank_line insert/state/group
update): a group has >= 1 line and >= 1 allocation, Σ lines = `amount_minor`, Σ allocations = `allocated_minor`
(`match_group_balance_check`); every line has its full amount, the group's currency and account
(`match_group_line_check`); a PROPOSED group owns exactly its lines in state PROPOSED, an APPROVED group in
MATCHED/RECONCILED, a REJECTED/REVERSED group owns none (`match_group_line_state_check`); a line pointing at a group is
one of its members (`bank_line_match_group_check`). These are programming errors (23514); the application checks first
and answers with a domain problem.

### 3.7 Views (SPEC 4.4, `security_invoker`, columns only added)
- `v_money_account`: SPEC columns + `state, bank_party_id, account_ref, last_statement_id, last_statement_end_date,
  last_closing_balance_minor, statement_gap_minor`.
- `v_bank_line`: SPEC columns + `line_no, reference_normalized, bank_reference, transaction_code, category_reference,
  bank_rule_id, bank_rule_version, categorized_at`.
- `v_match_group`: SPEC columns + `money_account_id, currency, value_date, allocated_minor, difference_account_key,
  tolerance_minor, search_complete, approval_request_id, rejected_by, rejected_at, reversed_by, reversed_at,
  claimed_by, claim_expires_at, version`.
- `v_match_item`: SPEC columns + `id, account_key, open_item_id, party_id`.
- `v_money_account_position` (new): per account the last statement and count/sum of lines per state, last booking date.

All carry `tenant_id, entity_id`.

### 3.8 Clone steps (`tenant_clone_step`, banking 6000-6999)
Functions in `public` (`set search_path = public, pg_temp`, execute revoked from public), every id through `remap_id`
(including ledger account, statement, statement line, open item, user, party and approval request ids, which their
owners remap the same way): 6000 `clone_banking_money_account`, 6100 `clone_banking_bank_rule`, 6200
`clone_banking_match_group` (leases not copied), 6300 `clone_banking_bank_line`, 6400 `clone_banking_match_item`.
Order follows the foreign keys; the deferred guards check the copy at commit.

## 4. State machines

Every transition below writes one audit event (section 16) and bumps `version`. Illegal transitions are refused by the
service with 409 (typed problem) before the database guard would refuse them.

### 4.1 Bank line

| From -> To | Trigger | Guards (application) | Effects |
|---|---|---|---|
| (new) -> UNMATCHED | process-statement | statement routed to an ACTIVE account, line amount <> 0, not yet copied | `bank_line` rows; SSE `bank-lines.changed` |
| UNMATCHED -> CATEGORIZED | ACTIVE bank rule (process-statement, auto-match step 0); manual coding (R2) | first matching rule by priority; SYSTEM_OF_RECORD only in a FINANCE_OPS entity; OWN_TRANSFER found its reference | `BankLineCategorized:{lineId}` |
| UNMATCHED -> PROPOSED | engine proposal; manual proposal | line locked FOR UPDATE and still UNMATCHED | `match_group_id` set |
| PROPOSED -> PROPOSED (other group) | a maker resolves an ambiguous group | the line is in the ambiguous group named by `resolvesMatchGroupId` | the old group -> REJECTED |
| PROPOSED -> MATCHED | the group's approval (auto or checker) | group APPROVED in the same transaction | `BankLineMatched:{groupId}` |
| PROPOSED -> UNMATCHED | the group rejected | group REJECTED in the same transaction | `match_group_id` null, `auto_match_at` stamped |
| MATCHED -> UNMATCHED | reversal | group APPROVED -> REVERSED, journal POSTED, line not RECONCILED | `BankMatchReversed:{groupId}` |
| MATCHED -> RECONCILED | period close (R2b) | the period's reconciliation statement has zero unexplained difference | none |

An expired lease never moves a line: the proposal returns to the queue and the line stays PROPOSED. "PROPOSED ->
UNMATCHED with no proposal left" (PRODUCT 4.2) happens only when its group is rejected.

### 4.2 Match group

| From -> To | Trigger | Guards | Effects |
|---|---|---|---|
| (new) -> PROPOSED | engine (RULE), maker (HUMAN), R3 AI | lines UNMATCHED; allocations within availability (section 7.1); difference rule (7.4); signature not REJECTED/REVERSED (RULE only) | items, lines PROPOSED, MATCH approval request (not for ambiguous) |
| PROPOSED -> APPROVED | `MatchApprovalHandler.onApproved` (policy auto-approval or the checker's decision) | checker holds an unexpired lease, is not the proposer, allocations still available | lines MATCHED, `BankLineMatched`, SHORT_REMITTANCE draft if short, statement transitions (6.4), lease cleared |
| PROPOSED -> REJECTED | `onRejected` (checker) or resolution of an ambiguous group (maker) | same lease guards for a checker; resolution: maker proposes a replacement over the same lines | lines UNMATCHED (or moved to the replacement), lease cleared, request cancelled if pending |
| APPROVED -> REVERSED | `POST /api/match-groups/{id}/reverse` | If-Match; `BankLineMatched` POSTED; no line RECONCILED | lines UNMATCHED, `BankMatchReversed` |

### 4.3 Bank rule
DRAFT -> ACTIVE (`activate`, If-Match; the code's ACTIVE version -> SUPERSEDED in the same transaction), ACTIVE ->
RETIRED (R2 endpoint; the Java API has no retire in R1). Activation re-runs categorization and matching of the
entity's UNMATCHED lines (section 6.3).

### 4.4 Money account
ACTIVE -> CLOSED (R2): only with no UNMATCHED or PROPOSED line. A CLOSED account receives no statement (routing
ignores it).

## 5. Money and signs

- Bank amount: + = credit on the statement (money in), - = debit. A group's `amount_minor` = Σ its lines.
- `ledger.v_open_item.balance_minor` is signed (+ = debit). An allocation has the sign of the item's balance, and the
  item's new balance is `balance - allocation`; it never crosses zero: `sign(a) = sign(available)` and
  `|a| <= |available|`. Money in clears debit items (REMITTANCE_IN_TRANSIT); money out clears credit items
  (PROVIDER_PAYABLE `PROVIDER_AP:{statementKey}`).
- `difference = amount - allocated`: < 0 (the bank paid less, fees withheld) posts to BANK_CHARGES, > 0 to SUSPENSE.
- Journal of `BankLineMatched`: Dr/Cr the account's BANK ledger account by `amount_minor`, the opposite side on each
  allocation's account with its open-item key, the difference on its key's account. Currency = the account's currency
  (R1: EGP = functional).

## 6. Jobs

### 6.1 `banking.process-statement` (payload `intake.StatementPublished(statementId, entityId, kind, counterpartyId, revision, supersedesStatementId)`)
One transaction (JobHandler), tenant bound, all entities in scope.
1. Load `intake.v_statement` by id. Not kind BANK -> done (audited skip). Lines already copied
   (`exists bank_line where statement_id = :id`) -> skip to step 9 (idempotent re-run).
2. Route: `select * from banking.money_account where entity_id = :entity and kind = 'BANK' and state = 'ACTIVE' and
   bank_party_id = :counterparty and currency = :currency [and account_ref = :accountRef] for update`. With
   `intake.v_statement.account_ref` (requested from intake) the account ref decides; without it, two candidates ->
   fail. No account -> `DomainException` 409 `money_account_not_found` (the job retries, then FAILED in the jobs
   screen; the fix is creating the account and retrying).
3. Revision (`revision > 1` or `supersedes_statement_id` set): bank statement revisions are not supported in R1 ->
   audited `bankstatement.revision_skipped`, done.
4. Order: `period_end <= last_statement_end_date` -> audited `bankstatement.out_of_order`, done (a missed earlier
   statement is a gap of the later one).
5. Continuity: `expected = coalesce(last_closing_balance_minor, opening_balance_minor)`. If
   `opening_balance_minor(statement) <> expected`: `gap = opening - expected`, `statement_gap_minor += gap`, enqueue
   `disputes.raise-exceptions` with a STATEMENT_GAP draft (evidence key `STATEMENT_GAP:{statementId}`, exposure
   `|gap|`, money account, previous statement id, both balances), audit `bankstatement.gap`. Lines are still processed.
   Footing (`opening + Σ lines = closing`) is intake's oracle; banking asserts it and fails the job on a mismatch.
6. Snapshot: read `intake.v_statement_line` (transaction lines only, `amount_minor <> 0`, by `line_no`); Java computes
   `narration = ArabicText.canonicalize(description)`, `narration_normalized = ArabicText.normalizeForMatch(...)`, the
   same for the reference; `bank_reference`, `transaction_code` from the MT940 payload. Batch insert (500 per batch)
   `on conflict (tenant_id, statement_line_id) do nothing`, state UNMATCHED, `auto_match_at` null.
7. Continuity columns: `last_statement_id, last_statement_end_date = period_end, last_closing_balance_minor =
   closing`, `version + 1`.
8. Categorize the new lines (section 9); each categorized line submits `BankLineCategorized`.
9. Enqueue `intake.transition-statement(statementId, PUBLISHED, MATCHED, SYSTEM, "bank lines created")` when the
   statement is still PUBLISHED; then `jobs.enqueue(banking.auto-match, AutoMatchJob(entity, account))` (plain
   enqueue: see 6.2).
10. Audit `bankstatement.processed` (counts, gap); after commit SSE `bank-lines.changed`.

### 6.2 `banking.auto-match` (payload `AutoMatchJob(entityId, moneyAccountId)`, dedupe key `banking.auto-match:{moneyAccountId}`)
One chunk per job run, one transaction.
1. `pg_advisory_xact_lock(hashtextextended('banking:auto-match:' || :account, 0))`: runs of one account serialize.
2. Allocation lock `pg_advisory_xact_lock(hashtextextended('banking:allocation:' || :entity || ':' || :currency, 0))`
   (section 14), then load the candidate pool once (7.1).
3. Chunk: `select ... from banking.bank_line where money_account_id = :a and state = 'UNMATCHED' and auto_match_at is
   null order by value_date, booking_date, line_no, id limit 200 for update skip locked`.
4. Step 0: apply ACTIVE rules (section 9) to the chunk; categorized lines leave it.
5. Strategy-major passes (7.3): each strategy runs over the chunk's remaining lines before the next strategy, so cheap
   certain matches consume items first. The first strategy that finds >= 1 solution for a line decides its outcome.
   Budget: 10 s engine time per chunk (the rest of the chunk is left for the next run).
6. For each outcome create the group (7.4); auto-approve when allowed (7.5).
7. `update banking.bank_line set auto_match_at = :now where id = any(:attempted)`.
8. If unattempted UNMATCHED lines remain: `jobs.enqueue` (plain) the next run. Triggers use `enqueueOnce`, which
   drops a request while a run is READY/RUNNING; the final re-check plus plain enqueues from process-statement make
   that race harmless (a duplicate run takes the lock and finds nothing).
9. After commit: SSE `auto-match.progress` (`AutoMatchProgress`), `match-queue.changed` for new proposals.

### 6.3 Re-match triggers
- Rule activation: for each ACTIVE account of the entity with UNMATCHED lines: `update bank_line set auto_match_at =
  null where money_account_id = :a and state = 'UNMATCHED'`, then `enqueueOnce`.
- `ClockAdvanceListener` (business days move, date windows widen): the same for every account with UNMATCHED lines.
- A rejection or reversal stamps `auto_match_at` (no immediate re-proposal); signatures stop the same RULE solution.

### 6.4 Statement transitions (job `intake.transition-statement`)
- BANK statement: PUBLISHED -> MATCHED after processing; MATCHED -> POSTED when none of its lines is UNMATCHED or
  PROPOSED (checked after each approval and categorization touching it). A reversal leaves it POSTED (intake has no
  backward transition; the reconciliation statement shows the reopened line).
- Remittance statement: POSTED -> BANKED in the approval transaction of a match whose allocation brings a
  `REMIT:{statementKey}` item's available balance to zero; the statement is `intake.v_statement` with that
  `statement_key`, state POSTED, latest revision. Not undone on reversal in R1 (section 20).

## 7. Matching engine (`app.mizan.banking.matching`)

`sealed interface MatchStrategy permits ExactReference, NormalizedReference, AmountDate, SubsetSum, FeeNetted` with
`MatchStrategyKind kind()` and `Outcome solve(LineView line, CandidatePool pool, Budget budget)`; `Outcome` = 0, 1 or
2+ `Solution(lines, allocations, differenceMinor, toleranceMinor, flags, evidence)` plus `complete`. Pure Java over an
in-memory pool: no SQL inside strategies, which makes brute-force unit tests possible. Engine version
`match-engine/1` (stored as `rule_version`).

### 7.1 Candidate pool and availability
Open items of the entity, in the account currency, of R1 candidate accounts (`REMITTANCE_IN_TRANSIT`,
`PROVIDER_PAYABLE`), with their available amount:

```sql
with reserved as (
    select mi.account_key, mi.open_item_key, sum(mi.amount_minor) as reserved_minor
    from banking.match_item mi
    join banking.match_group mg on mg.id = mi.match_group_id
    where mi.side = 'OPEN_ITEM' and mg.entity_id = :entity and mg.currency = :currency
      and ((mg.state = 'PROPOSED' and not mg.ambiguous)
           or (mg.state = 'APPROVED' and not exists (
                   select 1 from ledger.v_business_event be
                   where be.event_key = 'BankLineMatched:' || mg.id and be.status = 'POSTED')))
    group by mi.account_key, mi.open_item_key)
select oi.id, oi.account_system_key, oi.item_key, oi.party_id, oi.opened_on, oi.balance_minor,
       oi.balance_minor - coalesce(r.reserved_minor, 0) as available_minor
from ledger.v_open_item oi
left join reserved r on r.account_key = oi.account_system_key and r.open_item_key = oi.item_key
where oi.entity_id = :entity and oi.currency = :currency and oi.closed_on is null
  and oi.account_system_key in ('REMITTANCE_IN_TRANSIT', 'PROVIDER_PAYABLE')
  and oi.balance_minor - coalesce(r.reserved_minor, 0) <> 0
```

A group reserves its allocations while PROPOSED (not ambiguous) and while APPROVED until its journal is POSTED; after
that the ledger balance carries it. The pool is reduced in memory as the engine proposes. Every manual proposal and
approval recomputes availability for its keys under the allocation lock (section 14). The ledger's open-item CHECK (MZ009) is
the last line of defence.

### 7.2 Tolerance and windows
- Tolerance of a solution = `max(tolerance_minor, round_half_up(|amount| * tolerance_bp / 10000))` of the item party's
  `settlement.v_contract_terms` row effective at the line's value date; the minimum over parties for a mixed solution;
  0 without a contract.
- Date window (AMOUNT_DATE, SUBSET_SUM, FEE_NETTED): `value_date` between
  `platform_add_business_days(cal, opened_on, -2)` and
  `platform_add_business_days(cal, opened_on, greatest(10, expected_lag_bd + grace_bd))`, `cal =
  platform_entity_calendar(entity)`. Reference strategies have no window (a reference is strong evidence). In the R1
  tour this keeps NE-20261104 (8 BD before line 5) and NE-20261115 (7 BD before line 7) and drops NE-20261101 (18 BD
  before line 9), which becomes the leftover.

### 7.3 Strategies (in order)
1. **EXACT_REFERENCE.** Line tokens: the reference and the narration split on `[\s,;:()\[\]]+`. Item token: the
   segment of `item_key` after its last `:` (`REMIT:SWIFT:SWF-2026-09` -> `SWF-2026-09`). Solutions: items whose token
   equals a line token (case-sensitive). One item: allocation = the item's available amount when
   `|amount - available| <= tolerance` (difference to BANK_CHARGES/SUSPENSE); a shortfall beyond tolerance allocates
   the bank amount (partial clearing, flag `SHORT`, review); an excess beyond tolerance allocates the item and leaves
   the excess as difference (flag `OVER`, review). Two items with the token: ambiguous.
2. **NORMALIZED_REFERENCE.** As 1 with `ArabicText.normalizeForMatch` on both sides, plus "normalized narration
   contains the normalized item token" (spaces, Arabic-Indic digits, case, separators).
3. **AMOUNT_DATE.** Single items inside the window with `|amount - available| <= tolerance`, same sign. One: solution;
   two or more: ambiguous.
4. **SUBSET_SUM.** Per party, items inside the window with the line's sign and `|c| <= |T| + tol` (T = line amount);
   more than the cap (default 26, configurable 24-30) keeps the cap items nearest in date and sets
   `search_complete = false`. Meet in the middle: halves A and B (<= 13 items, <= 8,192 sums each), B sorted, for each
   a in A binary-search B for `[T - tol - a, T + tol - a]`; stop at the second distinct non-empty solution. Budget 150
   ms per line (checked every 1,024 steps; timeout -> `search_complete = false`). Solutions of all parties count
   together: one in total = unique, two = ambiguous.
5. **FEE_NETTED.** Many-to-many inside one party: (a) payouts netted with payables/refunds: signed meet in the middle
   over items of both signs (each allocation keeps its item's sign); (b) split transfers: subsets (<= 12) of the chunk's
   remaining lines of the same party hint whose sum equals one item within tolerance (one group with several
   BANK_LINE members). Own budget 150 ms; same ambiguity rule.

Evidence (jsonb) per strategy: matched tokens, date distances in business days, candidate count, cap and truncation,
elapsed ms, tolerance source (contract id and version).

### 7.4 Proposal creation
- `signature = sha256_hex("lines:" + sorted line ids joined by "," + "|items:" + sorted "accountKey/openItemKey/amount"
  joined by ",")`. A RULE solution whose signature equals a REJECTED or REVERSED group of the entity is dropped (the
  next solution or strategy is tried; none -> the line stays UNMATCHED for a human).
- Unique solution: group PROPOSED (RULE, strategy, `match-engine/1`, tolerance, evidence), items, lines PROPOSED; then
  `Approvals.open` (7.5).
- Ambiguous: group PROPOSED with `ambiguous = true`, the first solution (by earliest `opened_on`, then key) as items,
  the others in `alternatives`, no approval request, excluded from claim-next. A maker resolves it (section 11, POST
  /api/match-groups with `resolvesMatchGroupId`). The tour's line 7 waits here.
- Difference rule (engine and manual): a negative difference (bank paid less) only within tolerance; beyond it the
  allocation is partial and the remaining item balance raises SHORT_REMITTANCE on approval. A positive difference
  (SUSPENSE) is allowed but never auto-approved beyond tolerance.

### 7.5 Auto-approval
A RULE group auto-approves when: unique, `search_complete`, `|difference| <= tolerance`, no SHORT/OVER flag, and the
entity's MATCH policy ceiling covers `|amount|` (platform: `Approvals.open` returns APPROVED with `requiredLevels = 0`
and calls `onApproved` in the same transaction). Maker of a RULE request = the tenant's system user (`app_user` with
persona key `system`). For groups that must not auto-approve (ambiguous never opens one; HUMAN/AI; RULE with
incomplete search or beyond tolerance) banking passes `amount = null`, which the platform must treat as "never
auto-approve" (section 20). The MATCH seed policy: 1 level `matches:approve`, ceiling 500,000.00 EGP.

### 7.6 Determinism and budgets
Chunk and candidates in a fixed order (value date, booking date, line no, id; items by opened_on, key); MITM sorted
with stable ties; budgets only cut searches (never change a found unique solution into another). Unit tests replay the
generator's brute-force counts (line 5: 1 subset, line 7: 2).

## 8. Approval integration (`MatchApprovalHandler implements ApprovalSubjectHandler`)
- `subjectType()` = `MATCH`; `defaultPermission()` = `matches:approve`.
- `beforeDecision(request, decider, decision)`: lock the group (`for update`); PROPOSED and not ambiguous (409
  `match_group_not_proposed`); `claimed_by = decider` (409 `lease_not_held`) and `claim_expires_at > :now` (409
  `lease_expired`); `decider <> proposed_by` (403 `segregation_of_duties`; also the CHECK and the platform's MZ004 on
  maker); APPROVE re-checks availability of every allocation without the group's own reservation, under the
  allocation lock (409 `allocation_exceeds_open_amount`).
- `onApproved(request, approver)`: group APPROVED, `approved_by = requiredLevels == 0 ? null : approver`, lease cleared;
  lines MATCHED; `BusinessEvents.submit(BankLineMatched)` (document date = group value date); SHORT_REMITTANCE draft
  (evidence key `SHORT_REMITTANCE:{openItemKey}`) when flagged; statement transitions (6.4); audit `match.approved`.
- `onRejected(request, decider, reason)`: group REJECTED (`rejected_by/at/reason`, lease cleared); lines UNMATCHED,
  `match_group_id` null, `auto_match_at` stamped; audit `match.rejected`.
- Approve and reject go through `POST /api/approval-requests/{id}/decisions` (If-Match on the request version); the
  group DTO carries `approvalRequestId` and `approvalVersion`.

## 9. Bank rules (categorization)
A line matches a rule when all hold: rule ACTIVE; `money_account_id` null or equal; direction accepts the sign; when
`narration_any` is non-empty, one token is a substring of `narration_normalized`; when `reference_prefix` is set, the
reference or a raw narration token starts with it; `amount_min/max` bound `|amount|`. First match by (priority, code)
wins. OWN_TRANSFER takes `category_reference` = the first reference/narration token starting with
`transfer_reference_prefix` (no such token = no match). SYSTEM_OF_RECORD rules are refused outside FINANCE_OPS
entities. Update: `state = 'CATEGORIZED', category, category_reference, bank_rule_id, bank_rule_version,
categorized_at` where state UNMATCHED; then `BankLineCategorized` (document date = value date): BANK vs
BANK_CHARGES, TRANSFERS_IN_TRANSIT [`XFER:{reference}`] or SOR_CLEARING.

R1 seed rules (tour): `BANK-CHARGES` (priority 10, OUT, tokens for commission / account maintenance / `account
maintenance fee`), `OWN-TRANSFER` (20, ANY, prefix `XFER-`, transfer prefix `XFER-`), `RENT` (30, OUT, rent token,
SYSTEM_OF_RECORD). Priority makes line 4 (`عمولة تحويل XFER-20261112`) bank charges, not an own transfer. The DTB
credit `XFER-20261112` (+150,000.00) is categorized OWN_TRANSFER too, so `XFER:XFER-20261112` nets to zero.

## 10. Events (SPEC 4.3)
| Event | Key | Source | Document date | Payload record |
|---|---|---|---|---|
| BankLineMatched | `BankLineMatched:{groupId}` | banking / match_group / group id | group value date | `BankLineMatched` (+ `currency`, addition) |
| BankMatchReversed | `BankMatchReversed:{groupId}` | banking / match_group / group id | `AppClock.today()` | `BankMatchReversed` |
| BankLineCategorized | `BankLineCategorized:{lineId}` | banking / bank_line / line id | line value date | `BankLineCategorized` (+ `currency`, addition) |

Payload records validate their invariants (lines = allocations + difference; difference account iff difference;
OWN_TRANSFER needs its reference). Constants and key builders: `BankingEvents`.

## 11. REST endpoints (`app.mizan.banking.web`, tag `Banking`)
Entity from `X-Mizan-Entity` (`EntityContext.requireEntityId()`); user from the session. Mutations take `If-Match:
"<version>"` where marked (412 `stale_version` on a miss); GETs of versioned resources answer `ETag`.

| Endpoint | Permission | Flow |
|---|---|---|
| `GET /api/money-accounts?state&page&size` | banking:read | `v_money_account` join `v_money_account_position`, order by code; `PageResponse<MoneyAccountDto>` |
| `GET /api/bank-lines?moneyAccountId&state*&statementId&valueDateFrom&valueDateTo&amountMinor&q&cursor&limit` | banking:read | keyset on `(value_date, id)` ascending; cursor = base64url `valueDate|id`; `q`: `narration_normalized % normalize(q) or like`; `amountMinor` matches `abs(amount_minor)`; each line with its group summary (state, strategy, lease); `CursorPage<BankLineDto>` |
| `GET /api/bank-lines/{id}/candidates?limit&includeSuggestions` | banking:read | candidate finder: pool (7.1) filtered to the line's sign, scored `0.5 * (1 - min(1, abs(delta)/abs(amount))) + 0.3 / (1 + bd_distance) + 0.2 * word_similarity(normalized party name, narration_normalized)` (pg_trgm), top `limit`; `includeSuggestions` runs the strategies for this line as a dry run |
| `POST /api/match-groups` | matches:propose | manual proposal, below; 201 `MatchGroupDto` + ETag |
| `GET /api/match-groups/{id}` | banking:read | group, lines, allocations, alternatives, approval request id/version, the caller's actions; ETag |
| `POST /api/match-groups/claim-next?moneyAccountId` | matches:approve | lease SQL below; 200 `MatchGroupDto` or 204 |
| `POST /api/match-groups/{id}/claim` (If-Match) | matches:approve | lock; PROPOSED, not ambiguous (409 `match_group_ambiguous`); caller is not the proposer (403 `segregation_of_duties`); lease free, expired or the caller's (409 `lease_held`); set lease |
| `POST /api/match-groups/{id}/release` (If-Match) | matches:approve | holder = caller (409 `lease_not_held`); clear lease |
| `POST /api/match-groups/{id}/reverse` (If-Match, `{reason}`) | matches:approve | below |
| `GET /api/bank-rules?state&code&page&size` | banking:read | rule versions with `categorizedLines` count, order by code, rule_version desc |
| `POST /api/bank-rules` | bankrules:manage | new DRAFT (version 1, or max + 1 of the code; one DRAFT per code: 409 `bank_rule_draft_exists`); tokens normalized and deduplicated; checks of 3.2 and section 9 (422) |
| `POST /api/bank-rules/{id}/activate` (If-Match) | bankrules:manage | DRAFT (409 `bank_rule_not_draft`); the code's ACTIVE -> SUPERSEDED; DRAFT -> ACTIVE; re-match trigger (6.3) |
| `GET /api/reconciliation-statement?moneyAccountId&asOf` | banking:read | section 12 |

Approve/reject: `POST /api/approval-requests/{id}/decisions` (platform). Not in R1: money-account create/close and
manual categorization endpoints (Java API and R2).

**Claim-next** (real-time `:now`, lease 15 minutes, `app.banking.claim-lease` default `PT15M`):
```sql
update banking.match_group g
set claimed_by = :checker, claim_expires_at = :now + :lease, version = g.version + 1
where g.id = (select q.id from banking.match_group q
              where q.entity_id = :entity and q.state = 'PROPOSED' and not q.ambiguous
                and q.approval_request_id is not null
                and (q.claimed_by is null or q.claim_expires_at <= :now)
                and (q.proposed_by is null or q.proposed_by <> :checker)
                and (cast(:account as uuid) is null or q.money_account_id = :account)
              order by q.proposed_at, q.id
              for update skip locked
              limit 1)
returning g.*
```

**Manual proposal** (`ProposeMatchRequest(bankLineIds, allocations[{accountKey, openItemKey, amountMinor}],
resolvesMatchGroupId, note)`):
1. Lock lines `where id = any(:ids) and entity_id = :entity order by id for update`: all found (404), one account and
   currency (422 `lines_not_same_account`), each UNMATCHED or in the ambiguous group being resolved (409
   `bank_line_not_unmatched`).
2. Resolution: lock that group; PROPOSED and ambiguous (409 `match_group_not_ambiguous`); the request's lines = its
   lines (422 `resolve_lines_mismatch`).
3. Allocation lock; availability of the named keys (7.1): exists and open (404 `open_item_not_found`), candidate
   account (422 `open_item_not_matchable`), same currency (422 `currency_mismatch`), sign and size (409
   `allocation_exceeds_open_amount`).
4. Amount, allocated, difference, tolerance; negative difference beyond tolerance -> 422
   `difference_beyond_tolerance`.
5. Insert group (HUMAN, MANUAL, `proposed_by` = maker, evidence = the candidate scores shown), items; lines PROPOSED;
   the resolved group -> REJECTED (`rejected_by` = maker, reason `resolved by {newId}`).
6. `Approvals.open(MATCH, amount null, maker)`; `approval_request_id` set. Audit `match.proposed`; SSE.

**Reverse**: lock; If-Match; APPROVED (409 `match_not_approved`); no RECONCILED line (409 `bank_line_reconciled`);
`BankLineMatched:{id}` POSTED (409 `match_not_posted_yet`); group REVERSED (`reversed_by/at/reason`); lines MATCHED ->
UNMATCHED, `match_group_id` null, `auto_match_at` stamped; submit `BankMatchReversed`; audit `match.reversed`; SSE.

## 12. Reconciliation statement
For account A and `asOf` (default: `last_statement_end_date`, else `AppClock.today()`):
- **Bank balance**: closing balance of the latest statement of A with `period_end <= asOf` (statements of A =
  distinct `bank_line.statement_id` plus `last_statement_id`, read from `intake.v_statement`), plus Σ lines of later
  statements with `booking_date <= asOf`; with no such statement, `opening_balance_minor` + Σ lines with
  `booking_date <= asOf`.
- **Book balance**: `ledger.fn_account_balances(entity, asOf)` row of `ledger_account_id`.
- **Bank not in book**: lines with `booking_date <= asOf` whose journal is not in the book at `asOf`: UNMATCHED or
  PROPOSED lines, and MATCHED/CATEGORIZED lines whose event is not POSTED or whose journal is dated after `asOf`.
- **Book not in bank**: postings on the ledger account dated `<= asOf` that are neither the go-live opening nor from a
  banking event whose lines are booked `<= asOf` (R2: released payments, cheques).
- `unexplained = bankBalance - bankNotInBook + bookNotInBank - bookBalance`; zero is the close check. A statement gap
  shows up as unexplained, explained by its STATEMENT_GAP exception.

## 13. SSE topic `matching` (`banking:read`)
`auto-match.progress` (`AutoMatchProgress`, per chunk), `match-queue.changed` (`QueueChanged`, on propose, claim,
release, approve, reject, reverse), `bank-lines.changed` (`LinesChanged`, on process-statement and categorization).
Published after commit. Topic bean: `MatchingTopicConfiguration`.

## 14. Concurrency and locking
- Lock order: bank lines (by id) -> match group -> allocation advisory lock -> money account. Every path that changes
  reservations (engine chunk, manual proposal, approval) takes the allocation lock
  `hashtextextended('banking:allocation:' || entity || ':' || currency, 0)` before reading availability.
- Auto-match runs of one account serialize on `banking:auto-match:{account}`. The engine takes the allocation lock
  before its lines, but its line locks are `skip locked`, so it never waits behind a maker holding lines (no cycle).
  The approval path locks the group, then the allocation lock, then updates the lines only that group holds.
- Optimistic `version` + If-Match on groups and rules; claim-next is lock-free for checkers (`skip locked`).
- Leases and `auto_match_at` use the real clock passed as a parameter (`InstantSource`), never SQL `now()` in
  business SQL; business dates come from `AppClock.today()`.

## 15. Problem codes
404 `not_found` (entity types `money_account`, `bank_line`, `match_group`, `bank_rule`, `open_item`); 409
`money_account_not_found` (job), `bank_line_not_unmatched`, `match_group_not_proposed`, `match_group_ambiguous`,
`match_group_not_ambiguous`, `lease_held`, `lease_not_held`, `lease_expired`, `allocation_exceeds_open_amount`,
`match_not_approved`, `match_not_posted_yet`, `bank_line_reconciled`, `bank_rule_not_draft`,
`bank_rule_draft_exists`; 403 `segregation_of_duties`; 412 `stale_version`; 422 `lines_not_same_account`,
`resolve_lines_mismatch`, `open_item_not_matchable`, `currency_mismatch`, `difference_beyond_tolerance`,
`category_not_allowed`, validation. Database: MZ008 -> 409 immutable; MZ009 -> 409
`allocation_exceeds_open_amount`; constraint `match_group_no_self_approval` -> 403 `segregation_of_duties` (mapping
requested from platform).

## 16. Audit actions
`moneyaccount.created`, `bankstatement.processed`, `bankstatement.gap`, `bankstatement.revision_skipped`,
`bankstatement.out_of_order`, `bankline.categorized` (rule or user), `bankrule.created`, `bankrule.activated` (with
the superseded version), `match.proposed` (actor, strategy, signature), `match.auto_approved`, `match.claimed`,
`match.released`, `match.approved`, `match.rejected`, `match.resolved`, `match.reversed`. Engine audits are per group
(not per line); actor RULE for the engine, HUMAN for users, SYSTEM for jobs.

## 17. Edge cases
- Re-delivered `banking.process-statement`: unique `statement_line_id` + the "already copied" check make it a no-op.
- Zero-amount statement lines: not copied (the CHECK forbids them; they move no money).
- Two ACTIVE accounts with the same bank and currency and no `account_ref` on the statement: job fails with a clear
  message (no guessing).
- First statement after cut-over: continuity against `opening_balance_minor` (go-live bank balance).
- Bank statement revisions: skipped in R1 (audited).
- An item cleared elsewhere between proposal and approval: approval re-checks availability (409).
- Two checkers: `skip locked` gives each a different proposal; an expired lease returns it; approval checks the lease.
- A proposer who is also a checker never claims or approves their own proposal (claim-next skips it; CHECK).
- RULE proposals by the system user: the platform's maker check never blocks a human checker.
- Reversal before the journal posts: refused (409 `match_not_posted_yet`), so the ledger never reverses a missing
  journal; reversal in a closed period posts in the current open period (ledger's generation rules).
- Ambiguous group: never approved as is, never claimed; a maker resolves it; its line stays PROPOSED meanwhile.
- Same RULE solution rejected once: never proposed again (signature).
- Split transfer (two bank lines for one remittance): FEE_NETTED (b), one group with two BANK_LINE members.
- Negative net remittance (`PROVIDER_AP`): money out clears it, allocation negative.
- Candidate cap or time budget hit: proposal kept for review (`search_complete = false`), never auto-approved.
- Sandbox clones: leases are dropped; everything else (including approvals) is copied with remapped ids.

## 18. Test plan
Contracts phase (green): `BankingContractIT` (13): V60 applied; SPEC view columns and `security_invoker`; FORCE RLS
with tenant and RESTRICTIVE entity policies on every table; exact app grants (match_item append-only); clone steps
registered 6000-6400; **the R1 tour replayed through the database guards** (PCB-EGP, 10 lines, 4 categorized, 4 RULE
auto-approved, 1 ambiguous, the analyst's manual match approved by the finance manager after claiming, a reversal and a
re-proposal with a live lease); the refusals (self-approval, REVERSED->APPROVED, edits of proposals, decisions and
snapshots, uncategorizing, match_item update, unbalanced group, UNMATCHED->MATCHED); clone of a seed with remapped ids
and no leases, sandbox delete; clone of the SEED tenant keeps banking row counts; REST surface mapped with permissions
and summaries, in OpenAPI, 403 without permission, 501 with it. `BankingStateMachineTest` (4): Java transitions equal
SPEC 5.6, event keys and payload invariants.

Build phase:
- Unit: one test per state machine replaying every R1 tour transition (`BankLineTourTransitionsTest`,
  `MatchGroupTourTransitionsTest`, PRODUCT 4 rule); each strategy against brute force on generated pools (exact,
  normalized, amount/date windows on the Egypt calendar, MITM vs brute force for n <= 20, second-solution stop, cap and
  timeout flags, fee-netted signed and split cases); rule matching (priority, tokens, prefix, direction, OWN_TRANSFER
  reference); signature stability; reconciliation arithmetic.
- IT: process-statement (routing, continuity and STATEMENT_GAP draft, idempotency, categorization events,
  intake transition job); auto-match on the generator's PCB statement (lines 1, 5, 6, 8 auto-approved with their
  strategies, line 7 ambiguous with 2 solutions, line 9 leftover; 2, 3, 4, 10 categorized; DTB XFER nets to zero);
  claim-next with two concurrent checkers (`skip locked`), expiry, release; approval through the decisions endpoint
  (lease, self-approval 403, availability race 409); manual proposal and resolution of the ambiguous group; reversal
  guards; reconciliation statement zero unexplained after the tour; SSE events; entity isolation of every endpoint.
- Remove `everyEndpointIsReachableWithItsPermissionAndAnswersNotImplementedInTheContractPhase` when bodies land.

## 19. Decisions
- D1. `bank_line` is banking's own snapshot of intake's statement line (immutable columns + working state), one per
  statement line; zero-amount lines are not copied.
- D2. The review lease lives on `match_group` (`claimed_by`, `claim_expires_at`), not on `bank_line` as SPEC 5.6's
  table note says: the queue is of proposals (SPEC's claim SQL and PRODUCT 4.2 update `match_group`). Lines are
  protected by row locks, their state guard and `version`; the lease is visible on lines through their group.
- D3. Signs: allocations signed like the bank amount and the item balance (5); difference = amount - allocated.
- D4. Reservations: PROPOSED (non-ambiguous) groups and APPROVED groups until their journal posts; one allocation
  advisory lock per (entity, currency); the ledger CHECK stays the backstop.
- D5. Ambiguous RULE groups are PROPOSED with `ambiguous = true`, hold the first solution, list the others, have no
  approval request, are not claimable and are resolved by a maker's replacement proposal (the ambiguous group is then
  REJECTED by that maker).
- D6. RULE requests are opened with the tenant's system user as maker; `approved_by` is null when the policy
  auto-approved.
- D7. HUMAN, AI and non-auto-approvable RULE proposals open their request with `amount = null` (no auto-approval).
- D8. Strategy-major passes per chunk; first strategy with a solution decides; no date window for reference
  strategies; window `[-2 BD, +max(10, lag + grace) BD]` for the others.
- D9. Subset-sum cap 26 (24-30), budget 150 ms per line and strategy, chunk 200 lines / 10 s; timeouts never
  auto-approve.
- D10. A shortfall beyond tolerance is a partial allocation plus SHORT_REMITTANCE, never bank charges; a surplus goes to
  SUSPENSE and waits for a checker.
- D11. Bank statement revisions and out-of-order statements are skipped and audited in R1.
- D12. If-Match on claim, release, reverse and activate; no Idempotency-Key (SPEC marks none for banking; every
  mutation is guarded by state + version).
- D13. `POST /api/match-groups/{id}/claim` added (the workbench opens a specific proposal); the 12 paths SPEC 5.6 lists (titled "11")
  otherwise unchanged. Money-account and manual-categorization endpoints wait for R2.
- D14. Lease 15 minutes on the real clock; business dates from `AppClock`.
- D15. Payload additions: `currency` on `BankLineMatched` and `BankLineCategorized` (additive to SPEC 4.3).
- D16. Clone functions live in `public` (the platform runs steps with `search_path = public`) and qualify banking
  tables; leases are not cloned.
- D17. SYSTEM_OF_RECORD rules only for FINANCE_OPS entities (PRODUCT 4.2).

Build-phase decisions (R1):
- D18. Segregation of duties answers 409 `segregation_of_duties` (claim, decision), the same status the platform's
  approvals and `SqlStateProblems` use, instead of the 403 of section 15. Claiming an ambiguous or request-less group
  answers 409 `match_group_not_proposed`; `match_group_ambiguous` is kept for the Java API.
- D19. Activating a SYSTEM_OF_RECORD rule outside FINANCE_OPS answers 409 `category_requires_finance_ops` (section 15's
  `category_not_allowed` is not used).
- D20. If-Match headers are optional in the mapping and checked by `Problems.ifMatchVersion`: 428 `if_match_required`
  without one, 412 `stale_version` on a mismatch.
- D21. Continuity of the first statement: `coalesce(last_closing_balance_minor, go-live BANK_BALANCE line of the
  account code in the latest OPENING_ITEMS statement, opening_balance_minor)`. STATEMENT_GAP drafts name the bank
  party as `providerPartyId` and trigger on the statement's period start.
- D22. Routing: candidates are the entity's ACTIVE BANK accounts of the statement's bank and currency; an account whose
  `account_ref` equals the statement's (spaces and dashes ignored) wins; otherwise the only account with no or the
  same ref; none -> 409 `money_account_not_found`, several -> 409 `money_account_ambiguous` (the job fails visibly).
- D23. The candidate finder scores higher-is-better (0.5 amount + 0.3 date + 0.2 pg_trgm `word_similarity` of the
  party's normalized names without parenthesized notes); candidates ignore the date window (the leftover of line 9 is
  outside it and still ranks first); it answers 409 `bank_line_not_unmatched` for lines neither UNMATCHED nor held by
  an ambiguous group. Suggestions are a dry run of the strategies over the current pool.
- D24. Flags: a solution's SHORT/OVER flags are stored in `evidence.flags`; flagged solutions are never auto-approved.
  On approval, a REMIT allocation that leaves money on the item of a SHORT-flagged group raises a SHORT_REMITTANCE
  draft (key `SHORT_REMITTANCE:{openItemKey}`, the item's party, the remaining amount, the group's value date). A
  manual partial allocation of a REMIT item is flagged SHORT at proposal.
- D25. Statement transitions are enqueued with `enqueueOnce` (dedupe `banking:{statementId}:{to}`): PUBLISHED->MATCHED
  after processing, MATCHED->POSTED when no line of the statement is UNMATCHED or PROPOSED (after a chunk and after
  an approval), POSTED->BANKED for the latest non-superseded remittance statement of a REMIT item whose availability
  reaches zero. A reversal asks BANKED->POSTED only if intake's `StatementState` ever allows it (it does not today).
- D26. A rejection stamps `auto_match_at` on the freed lines (no immediate re-proposal); the clock listener and rule
  activations clear the stamps of UNMATCHED lines and wake one auto-match run per account. Signatures of REJECTED and
  REVERSED groups block the same RULE solution forever.
- D27. Read-side additions (additive): `BankLineDto.matchGroupId`, `MatchGroupDto.items` (`MatchItemDto`, every stored
  member with its side), `MatchCandidateDto.amountMinor` (the item's available amount).
- D28 (integration phase, seed lane). V61 makes `banking.match_group_check()` and `banking.bank_line_check()` SECURITY
  DEFINER. They back deferred constraint triggers, which fire at commit as the session user: cloning a seed that holds
  match groups (inside `platform_clone_tenant`, committed as `mizan_cloner`) failed with "permission denied for schema
  banking". The checks are unchanged; found by the seed's clone spike (docs/spec/seed.md).
- D29 (integration phase, tour lane). `claimNext` takes a transaction advisory lock per entity and checker
  (`banking:claim-next:<entity>:<checker>`) before it looks for a held lease. Two parallel claim-next calls of one checker
  each saw "no lease held" and each leased a different proposal; `ConcurrencyIT` caught it in a full verify.

## Seed hooks
`app.mizan.banking.BankingSeedApi` (bean `BankingSeedService`), called by the seed builder with the tenant bound and the
entity in scope, after the ledger chart (1110, 1120) and the BANK parties PCB and DTB exist and, ideally, after the
go-live OPENING_ITEMS file is published (its BANK_BALANCE lines become the accounts' opening balances; otherwise 0, and
continuity still reads the go-live lines when the first statement arrives):

```java
BankingSeedApi.SeedResult installSeed(UUID entityId, LocalDate openingDate);
```

- Money accounts: `PCB-EGP` (bank PCB, ledger 1110) and `DTB-EGP` (bank DTB, ledger 1120), EGP, through
  `MoneyAccounts.create` (audited `moneyaccount.created`).
- Bank rules, created and activated through `BankRules` (audited): `BANK-CHARGES` (priority 10, OUT, narration
  'عمولة تحويل', 'مصاريف إدارة حساب', 'ACCOUNT MAINTENANCE FEE'), `WAREHOUSE-RENT` (20, OUT, 'خصم إيجار مخزن العبور',
  SYSTEM_OF_RECORD, FINANCE_OPS entities only), `OWN-TRANSFER` (30, ANY, reference prefix and transfer prefix `XFER-`).
  Charges run before the own transfer because the PCB fee line also carries the XFER reference.
- Idempotent: existing account codes and rule codes are kept. Tested by `BankingFlowIT`.
- After publishing BANK statements, the seed builder only needs to run the job queue: intake enqueues
  `banking.process-statement`, which categorizes and wakes `banking.auto-match`.

## 20. Needs from other lanes and the integrator
- Platform: `Approvals.open` must never auto-approve when `amount` is null (or add an explicit flag); map constraint
  `match_group_no_self_approval` to 403 `segregation_of_duties` in `SqlStateProblems`; a Java way to get the tenant's
  system user id (persona `system`).
- Intake: `account_ref` on `intake.v_statement` (MT940 `:25:`, XLSX account number) for routing; accept banking's
  transitions PUBLISHED->MATCHED->POSTED for BANK statements and POSTED->BANKED for remittance statements; decide
  whether a reversal may move BANKED back to POSTED.
- Disputes: accept STATEMENT_GAP and SHORT_REMITTANCE drafts from banking (evidence keys above).
- Ledger/postingrules: posting rules for the three events (SPEC 4.3) may read the added `currency`.
- Seed: create money accounts and rules through `MoneyAccounts`/`BankRules`, and run `Matching.autoMatch`.

## R3 decisions (match suggestions, r3.md 5)

- **Candidate finder:** an open item that neither fits the amount (alone or in a combination) nor is named by the
  narration is left out; the provider's name only ranks. No suggestion with such an item could pass the validators.
- **One run per entity at a time:** the job's dedupe key is the entity, else 409 `suggestion_in_progress`. The whole
  run is one transaction; the lines are locked before anything is written.
- **Re-evaluation:** after a person approves a match, other ambiguous groups that offered one of its items are
  rejected with `candidates_changed` and auto-match runs again. So approving December line 1 (NE-20261118 +
  NE-20261126) lets the engine match November line 7 to NE-20261115 on its own.
- **Aliases:** there is no alias table, so `aliases` in the prompt is always empty; the two provider names are used.
- **References:** a statement is also named by its number alone when that has at least 8 digits (`كشف 20261023`).
- **Few-shots and the hero fixture** are built by `MatchSuggestFixturesTest` from dev items and the tour's data; it
  fails when they are stale. The answers are hand-written.
- **Narration rule:** the offline baseline (names, periods and aliases, proven by the same validators) is scored beside
  the R1 pipeline in `target/artifacts/eval-baseline-match-suggest.json`. The gate answers `SHIP_THE_RULE` when a live
  run does not beat it by more than 0.05 coverage (r3.md 6.2).
