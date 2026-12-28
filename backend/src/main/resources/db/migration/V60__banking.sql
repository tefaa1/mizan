-- V60: banking, cash and reconciliation (PRODUCT module 6 and 4.2, SPEC 5.6). Design: docs/spec/banking.md.
--
-- Tables: money_account (bank, cash box, wallet, card accounts), bank_rule (versioned categorization rules),
-- match_group + match_item (a proposed or approved match of bank lines to ledger open items) and bank_line (the
-- bank-side working state of a BANK statement line, a snapshot of intake's statement line).
--
-- Conventions: every table carries tenant_id (FORCE RLS, tenant_isolation) and entity_id (RESTRICTIVE entity_scope);
-- amounts are bigint minor units with a currency; ids of other modules (ledger accounts, intake statements and lines,
-- ledger open items) are plain uuids or keys without foreign keys, because modules never share tables (SPEC 4.1);
-- business dates come from the application (:today), never now()/current_date. created_at and lease times are real
-- time. Guards: BEFORE UPDATE triggers keep what was proposed immutable (MZ008) and allow only the documented state
-- transitions; DEFERRABLE constraint triggers prove, at commit, that each match group balances and owns its lines.

create schema if not exists banking;
comment on schema banking is 'Banking, cash and reconciliation (docs/spec/banking.md).';

grant usage on schema banking to mizan_app;
-- Tables created later in this schema are readable only; each table below grants exactly the writes it needs.
alter default privileges in schema banking grant select on tables to mizan_app;

-- 1. Money accounts -----------------------------------------------------------------------------------------------------
create table banking.money_account (
    id                         uuid        primary key,
    tenant_id                  uuid        not null references tenant (id) on delete cascade,
    entity_id                  uuid        not null references legal_entity (id),
    code                       text        not null check (code ~ '^[A-Z0-9][A-Z0-9_-]{0,31}$'),
    kind                       text        not null check (kind in ('BANK', 'CASH_BOX', 'WALLET', 'CARD')),
    name                       text        not null check (btrim(name) <> ''),
    bank_party_id              uuid        null references party (id),
    bank_name                  text        null,
    currency                   char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    iban_last4                 text        null check (iban_last4 ~ '^[0-9A-Z]{4}$'),
    account_ref                text        null check (account_ref is null or btrim(account_ref) <> ''),
    ledger_account_id          uuid        not null,
    opening_balance_minor      bigint      not null default 0,
    opening_date               date        not null,
    state                      text        not null default 'ACTIVE' check (state in ('ACTIVE', 'CLOSED')),
    last_statement_id          uuid        null,
    last_statement_end_date    date        null,
    last_closing_balance_minor bigint      null,
    statement_gap_minor        bigint      not null default 0,
    version                    int         not null default 0,
    created_at                 timestamptz not null default now(),
    unique (entity_id, code),
    constraint money_account_bank_party_check check (kind <> 'BANK' or bank_party_id is not null),
    constraint money_account_last_statement_check check (
        (last_statement_id is null) = (last_statement_end_date is null)
        and (last_statement_id is null) = (last_closing_balance_minor is null))
);
create unique index money_account_ref_idx on banking.money_account (entity_id, account_ref) where account_ref is not null;
create index money_account_bank_party_idx on banking.money_account (entity_id, bank_party_id, currency)
    where state = 'ACTIVE';
select platform_enable_rls('banking.money_account');
select platform_enable_entity_rls('banking.money_account');
grant select, insert, update on banking.money_account to mizan_app;

comment on table banking.money_account is
    'A place money sits: a bank current account (R1), a cash box, a wallet or a company card (R2). Statements of its '
    'bank party in its currency become its bank lines.';
comment on column banking.money_account.code is 'Short code unique per entity, e.g. PCB-EGP.';
comment on column banking.money_account.kind is 'BANK, CASH_BOX, WALLET or CARD (R1 uses BANK).';
comment on column banking.money_account.bank_party_id is
    'The bank (party of kind BANK); a BANK statement is routed to the ACTIVE account of its counterparty and currency.';
comment on column banking.money_account.bank_name is 'Display name of the bank as printed on statements.';
comment on column banking.money_account.iban_last4 is 'Last four characters of the IBAN or account number (display only).';
comment on column banking.money_account.account_ref is
    'Account identifier printed on statements (MT940 :25:, the XLSX account number); disambiguates two accounts of the '
    'same bank and currency.';
comment on column banking.money_account.ledger_account_id is
    'The ledger account (ledger.v_account, system key BANK, postable) its journals hit; checked by the application.';
comment on column banking.money_account.opening_balance_minor is
    'The go-live bank balance at opening_date (the day before the cut-over): the expected opening of the first statement.';
comment on column banking.money_account.opening_date is 'Date of opening_balance_minor (the opening period end).';
comment on column banking.money_account.last_statement_id is 'The latest BANK statement processed (intake.v_statement.id).';
comment on column banking.money_account.last_statement_end_date is 'Period end of last_statement_id.';
comment on column banking.money_account.last_closing_balance_minor is
    'Closing balance of last_statement_id: the expected opening of the next statement (balance continuity).';
comment on column banking.money_account.statement_gap_minor is
    'Sum of the STATEMENT_GAP differences accepted so far (opening minus expected opening, signed).';
comment on column banking.money_account.version is 'Optimistic concurrency version (If-Match / ETag).';

-- 2. Bank rules ---------------------------------------------------------------------------------------------------------
-- A versioned, closed rule: conditions on direction, normalized narration tokens, reference prefix and absolute amount;
-- the action is a category. At most one ACTIVE version per code; activating a version supersedes the previous one.
create table banking.bank_rule (
    id                        uuid        primary key,
    tenant_id                 uuid        not null references tenant (id) on delete cascade,
    entity_id                 uuid        not null references legal_entity (id),
    code                      text        not null check (code ~ '^[A-Z0-9][A-Z0-9_-]{0,47}$'),
    rule_version              int         not null check (rule_version >= 1),
    name                      text        not null check (btrim(name) <> ''),
    state                     text        not null default 'DRAFT'
        check (state in ('DRAFT', 'ACTIVE', 'SUPERSEDED', 'RETIRED')),
    priority                  int         not null default 100 check (priority between 0 and 10000),
    money_account_id          uuid        null references banking.money_account (id),
    direction                 text        not null default 'ANY' check (direction in ('IN', 'OUT', 'ANY')),
    narration_any             text[]      not null default '{}'
        check (array_position(narration_any, '') is null and array_position(narration_any, null) is null),
    reference_prefix          text        null check (reference_prefix is null or btrim(reference_prefix) <> ''),
    amount_min_minor          bigint      null check (amount_min_minor >= 0),
    amount_max_minor          bigint      null check (amount_max_minor >= 0),
    category                  text        not null check (category in ('BANK_CHARGES', 'OWN_TRANSFER', 'SYSTEM_OF_RECORD')),
    transfer_reference_prefix text        null
        check (transfer_reference_prefix is null or btrim(transfer_reference_prefix) <> ''),
    created_by                uuid        not null references app_user (id),
    activated_by              uuid        null references app_user (id),
    activated_at              timestamptz null,
    superseded_at             timestamptz null,
    version                   int         not null default 0,
    created_at                timestamptz not null default now(),
    unique (entity_id, code, rule_version),
    constraint bank_rule_condition_check check (cardinality(narration_any) > 0 or reference_prefix is not null),
    constraint bank_rule_amount_range_check check (
        amount_min_minor is null or amount_max_minor is null or amount_min_minor <= amount_max_minor),
    constraint bank_rule_transfer_check check ((category = 'OWN_TRANSFER') = (transfer_reference_prefix is not null)),
    constraint bank_rule_activation_check check (
        (activated_at is null) = (activated_by is null)
        and (state = 'DRAFT') = (activated_at is null)
        and (state in ('SUPERSEDED', 'RETIRED')) = (superseded_at is not null))
);
create unique index bank_rule_one_active_idx on banking.bank_rule (entity_id, code) where state = 'ACTIVE';
create index bank_rule_active_idx on banking.bank_rule (entity_id, priority, code) where state = 'ACTIVE';
create index bank_rule_account_idx on banking.bank_rule (money_account_id) where money_account_id is not null;
select platform_enable_rls('banking.bank_rule');
select platform_enable_entity_rls('banking.bank_rule');
grant select, insert, update on banking.bank_rule to mizan_app;

comment on table banking.bank_rule is
    'Versioned bank rules that categorize bank lines (bank charges, own-account transfers, booked in the system of '
    'record). The finance manager creates DRAFT versions and activates them; every activation is audited.';
comment on column banking.bank_rule.code is 'Stable rule code; versions of one rule share it.';
comment on column banking.bank_rule.rule_version is 'Version number of the rule within its code (1, 2, ...).';
comment on column banking.bank_rule.state is 'DRAFT -> ACTIVE -> SUPERSEDED (by the next activated version) or RETIRED.';
comment on column banking.bank_rule.priority is 'Lower runs first; ties by code. The first matching ACTIVE rule wins.';
comment on column banking.bank_rule.money_account_id is 'Restricts the rule to one money account; null = every account.';
comment on column banking.bank_rule.direction is 'IN (credits, amount > 0), OUT (debits, amount < 0) or ANY.';
comment on column banking.bank_rule.narration_any is
    'Tokens normalized with ArabicText.normalizeForMatch; the rule matches when the normalized narration contains any.';
comment on column banking.bank_rule.reference_prefix is
    'The line matches when its reference, or a narration token, starts with this prefix (case-sensitive, no regex).';
comment on column banking.bank_rule.amount_min_minor is 'Lower bound of the absolute line amount (inclusive).';
comment on column banking.bank_rule.amount_max_minor is 'Upper bound of the absolute line amount (inclusive).';
comment on column banking.bank_rule.category is 'Category given to matching lines: BANK_CHARGES, OWN_TRANSFER, SYSTEM_OF_RECORD.';
comment on column banking.bank_rule.transfer_reference_prefix is
    'OWN_TRANSFER only: the first reference or narration token with this prefix becomes the transfer reference '
    '(open item XFER:{reference} in TRANSFERS_IN_TRANSIT).';
comment on column banking.bank_rule.version is 'Optimistic concurrency version (If-Match / ETag), not the rule version.';

-- 3. Match groups -------------------------------------------------------------------------------------------------------
-- One proposal (or approved match) of one or more bank lines of one money account against one or more ledger open
-- items. Signs: amount_minor is the signed bank amount (+ = money in); each OPEN_ITEM allocation uses the same sign
-- convention (clearing reduces the item balance by the allocation); difference = amount - allocated, < 0 posts to
-- BANK_CHARGES, > 0 to SUSPENSE.
create table banking.match_group (
    id                     uuid        primary key,
    tenant_id              uuid        not null references tenant (id) on delete cascade,
    entity_id              uuid        not null references legal_entity (id),
    money_account_id       uuid        not null references banking.money_account (id),
    state                  text        not null default 'PROPOSED'
        check (state in ('PROPOSED', 'APPROVED', 'REJECTED', 'REVERSED')),
    actor_kind             text        not null check (actor_kind in ('RULE', 'HUMAN', 'AI')),
    strategy               text        not null check (strategy in ('EXACT_REFERENCE', 'NORMALIZED_REFERENCE',
                                                                    'AMOUNT_DATE', 'SUBSET_SUM', 'FEE_NETTED',
                                                                    'MANUAL', 'AI_SUGGESTION')),
    rule_version           text        null check (rule_version is null or btrim(rule_version) <> ''),
    ambiguous              boolean     not null default false,
    search_complete        boolean     not null default true,
    alternatives           jsonb       not null default '[]'::jsonb check (jsonb_typeof(alternatives) = 'array'),
    currency               char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    amount_minor           bigint      not null check (amount_minor <> 0),
    allocated_minor        bigint      not null,
    difference_minor       bigint      not null,
    difference_account_key text        null check (difference_account_key in ('BANK_CHARGES', 'SUSPENSE')),
    tolerance_minor        bigint      not null default 0 check (tolerance_minor >= 0),
    value_date             date        not null,
    evidence               jsonb       not null default '{}'::jsonb check (jsonb_typeof(evidence) = 'object'),
    signature              text        not null check (signature ~ '^[0-9a-f]{64}$'),
    note                   text        null,
    proposed_by            uuid        null references app_user (id),
    proposed_at            timestamptz not null default now(),
    approval_request_id    uuid        null references approval_request (id),
    approved_by            uuid        null references app_user (id),
    approved_at            timestamptz null,
    rejected_by            uuid        null references app_user (id),
    rejected_at            timestamptz null,
    rejection_reason       text        null,
    reversed_by            uuid        null references app_user (id),
    reversed_at            timestamptz null,
    reversal_reason        text        null,
    claimed_by             uuid        null references app_user (id),
    claim_expires_at       timestamptz null,
    version                int         not null default 0,
    created_at             timestamptz not null default now(),
    -- segregation of duties: the checker is never the proposer (also checked by the approval handler and MZ004)
    constraint match_group_no_self_approval check (
        approved_by is null or proposed_by is null or approved_by <> proposed_by),
    constraint match_group_difference_check check (difference_minor = amount_minor - allocated_minor),
    constraint match_group_difference_account_check check ((difference_minor = 0) = (difference_account_key is null)),
    constraint match_group_actor_check check (
        (actor_kind = 'RULE') = (proposed_by is null)
        and (actor_kind = 'HUMAN') = (strategy = 'MANUAL')
        and (actor_kind = 'AI') = (strategy = 'AI_SUGGESTION')
        and (actor_kind = 'HUMAN') = (rule_version is null)),
    -- ambiguous solutions never auto-match and are never approved as proposed: a maker resolves them
    constraint match_group_ambiguous_check check (
        not ambiguous or (actor_kind = 'RULE' and approval_request_id is null and state in ('PROPOSED', 'REJECTED'))),
    constraint match_group_lease_check check (
        (claimed_by is null) = (claim_expires_at is null) and (claimed_by is null or state = 'PROPOSED')),
    constraint match_group_approved_check check (
        (state in ('APPROVED', 'REVERSED')) = (approved_at is not null)
        and (approved_by is null or approved_at is not null)
        and (approved_at is null or approved_by is not null or actor_kind = 'RULE')),
    constraint match_group_rejected_check check (
        (state = 'REJECTED') = (rejected_at is not null)
        and (rejected_at is null or rejection_reason is not null)
        and (rejected_by is null or rejected_at is not null)),
    constraint match_group_reversed_check check (
        (state = 'REVERSED') = (reversed_at is not null)
        and (reversed_at is null or (reversed_by is not null and reversal_reason is not null))
        and (reversed_by is null or reversed_at is not null))
);
create index match_group_queue_idx on banking.match_group (entity_id, proposed_at, id)
    where state = 'PROPOSED' and not ambiguous;
create index match_group_account_idx on banking.match_group (money_account_id, state);
create unique index match_group_approval_request_idx on banking.match_group (approval_request_id)
    where approval_request_id is not null;
create index match_group_signature_idx on banking.match_group (entity_id, signature)
    where state in ('REJECTED', 'REVERSED');
create index match_group_claimed_by_idx on banking.match_group (claimed_by) where claimed_by is not null;
select platform_enable_rls('banking.match_group');
select platform_enable_entity_rls('banking.match_group');
grant select, insert, update on banking.match_group to mizan_app;

comment on table banking.match_group is
    'A match of bank lines to ledger open items: PROPOSED -> APPROVED -> REVERSED, PROPOSED -> REJECTED. Approval goes '
    'through the MATCH approval request; an APPROVED group submits BankLineMatched:{id}, a REVERSED one BankMatchReversed.';
comment on column banking.match_group.state is 'PROPOSED, APPROVED, REJECTED or REVERSED.';
comment on column banking.match_group.actor_kind is 'Who proposed: RULE (the matching engine), HUMAN (a maker) or AI (R3).';
comment on column banking.match_group.strategy is
    'Engine strategy that found it (EXACT_REFERENCE, NORMALIZED_REFERENCE, AMOUNT_DATE, SUBSET_SUM, FEE_NETTED), MANUAL '
    'for a human proposal, AI_SUGGESTION for an accepted AI suggestion.';
comment on column banking.match_group.rule_version is
    'Version of the matching configuration that proposed it (e.g. match-engine/1); AI: the model version; HUMAN: null.';
comment on column banking.match_group.ambiguous is
    'The strategy found two or more solutions; the group holds the first, alternatives the others. Never approved as is.';
comment on column banking.match_group.search_complete is
    'False when the candidate cap or the time budget cut the search: uniqueness is unproven, so no auto-approval.';
comment on column banking.match_group.alternatives is
    'Other solutions found: [{"openItems": [{"accountKey", "openItemKey", "amountMinor"}], "differenceMinor"}].';
comment on column banking.match_group.amount_minor is 'Signed sum of the bank lines (+ = money in).';
comment on column banking.match_group.allocated_minor is 'Signed sum of the open-item allocations (same sign convention).';
comment on column banking.match_group.difference_minor is 'amount_minor - allocated_minor, posted to difference_account_key.';
comment on column banking.match_group.difference_account_key is
    'Ledger system key of the difference: BANK_CHARGES (difference < 0) or SUSPENSE (difference > 0); null when zero.';
comment on column banking.match_group.tolerance_minor is
    'Contract tolerance that applied (max of tolerance_minor and tolerance_bp of the amount); 0 when none.';
comment on column banking.match_group.value_date is 'Latest value date of its bank lines: the document date of its journal.';
comment on column banking.match_group.evidence is
    'Why the engine or the maker proposed it: strategy inputs (reference tokens, date distances in business days, '
    'candidate count, elapsed time, candidate-finder scores).';
comment on column banking.match_group.signature is
    'SHA-256 (hex) of the solution: sorted bank line ids and sorted (account key, open item key, amount). A RULE '
    'solution equal to a REJECTED or REVERSED group of the same entity is never proposed again.';
comment on column banking.match_group.proposed_by is 'The maker (HUMAN, AI); null for RULE proposals.';
comment on column banking.match_group.approval_request_id is
    'The MATCH approval request (public.approval_request); null while ambiguous.';
comment on column banking.match_group.approved_by is 'The checker; null only when the policy auto-approved a RULE proposal.';
comment on column banking.match_group.claimed_by is 'Review lease holder (claim-next / claim); never the proposer.';
comment on column banking.match_group.claim_expires_at is 'Real time the review lease ends; an expired lease returns it to the queue.';
comment on column banking.match_group.version is 'Optimistic concurrency version (If-Match / ETag).';

-- 4. Bank lines ---------------------------------------------------------------------------------------------------------
-- The snapshot of one BANK statement line taken by banking.process-statement (the statement line itself belongs to
-- intake), plus its working state. Zero-amount lines are not copied.
create table banking.bank_line (
    id                   uuid        primary key,
    tenant_id            uuid        not null references tenant (id) on delete cascade,
    entity_id            uuid        not null references legal_entity (id),
    money_account_id     uuid        not null references banking.money_account (id),
    statement_id         uuid        not null,
    statement_line_id    uuid        not null,
    line_no              int         not null check (line_no >= 1),
    booking_date         date        not null,
    value_date           date        not null,
    amount_minor         bigint      not null check (amount_minor <> 0),
    currency             char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    narration            text        not null default '',
    narration_normalized text        not null default '',
    reference            text        null,
    reference_normalized text        null,
    bank_reference       text        null,
    transaction_code     text        null,
    state                text        not null default 'UNMATCHED'
        check (state in ('UNMATCHED', 'PROPOSED', 'MATCHED', 'RECONCILED', 'CATEGORIZED')),
    category             text        null check (category in ('BANK_CHARGES', 'OWN_TRANSFER', 'SYSTEM_OF_RECORD')),
    category_reference   text        null,
    bank_rule_id         uuid        null references banking.bank_rule (id),
    bank_rule_version    int         null,
    categorized_by       uuid        null references app_user (id),
    categorized_at       timestamptz null,
    match_group_id       uuid        null references banking.match_group (id),
    auto_match_at        timestamptz null,
    version              int         not null default 0,
    created_at           timestamptz not null default now(),
    unique (tenant_id, statement_line_id),
    constraint bank_line_categorization_check check (
        (state = 'CATEGORIZED') = (category is not null)
        and (category is null) = (categorized_at is null)
        and (bank_rule_id is null) = (bank_rule_version is null)
        and (category is null or bank_rule_id is not null or categorized_by is not null)
        and (category is distinct from 'OWN_TRANSFER' or category_reference is not null)),
    constraint bank_line_match_check check ((state in ('PROPOSED', 'MATCHED', 'RECONCILED')) = (match_group_id is not null))
);
create index bank_line_account_state_idx on banking.bank_line (money_account_id, state, value_date, id);
create index bank_line_account_value_date_idx on banking.bank_line (money_account_id, value_date, id);
create index bank_line_statement_idx on banking.bank_line (statement_id, line_no);
create index bank_line_match_group_idx on banking.bank_line (match_group_id) where match_group_id is not null;
create index bank_line_rule_idx on banking.bank_line (bank_rule_id) where bank_rule_id is not null;
create index bank_line_narration_trgm_idx on banking.bank_line using gin (narration_normalized public.gin_trgm_ops);
select platform_enable_rls('banking.bank_line');
select platform_enable_entity_rls('banking.bank_line');
grant select, insert, update on banking.bank_line to mizan_app;

comment on table banking.bank_line is
    'Bank-side working state of a BANK statement line: UNMATCHED -> PROPOSED -> MATCHED -> RECONCILED, PROPOSED -> '
    'UNMATCHED, MATCHED -> UNMATCHED (reversal), UNMATCHED -> CATEGORIZED.';
comment on column banking.bank_line.statement_id is 'intake.v_statement.id of the BANK statement (no cross-module FK).';
comment on column banking.bank_line.statement_line_id is 'intake.v_statement_line.id; one bank line per statement line.';
comment on column banking.bank_line.line_no is 'Line number within the statement.';
comment on column banking.bank_line.booking_date is 'Date the bank booked the line (statement txn_date).';
comment on column banking.bank_line.value_date is 'Value date (statement value_date, else the booking date).';
comment on column banking.bank_line.amount_minor is 'Signed amount: + = credit on the statement (money in), - = debit.';
comment on column banking.bank_line.narration is 'Narration as printed, canonicalized (ArabicText.canonicalize).';
comment on column banking.bank_line.narration_normalized is
    'ArabicText.normalizeForMatch(narration): the form of rule tokens and trigram similarity (GIN pg_trgm index).';
comment on column banking.bank_line.reference is 'Customer reference (MT940 :61: reference, else the statement reference).';
comment on column banking.bank_line.reference_normalized is 'ArabicText.normalizeForMatch(reference).';
comment on column banking.bank_line.bank_reference is 'The bank''s own reference (MT940 after //).';
comment on column banking.bank_line.transaction_code is 'MT940 transaction type (NTRF, NCHG, ...); null for spreadsheets.';
comment on column banking.bank_line.state is 'UNMATCHED, PROPOSED, MATCHED, RECONCILED (set at period close, R2b) or CATEGORIZED.';
comment on column banking.bank_line.category is 'BANK_CHARGES, OWN_TRANSFER or SYSTEM_OF_RECORD when CATEGORIZED.';
comment on column banking.bank_line.category_reference is 'OWN_TRANSFER: the transfer reference (XFER:{reference}).';
comment on column banking.bank_line.bank_rule_id is 'The rule version that categorized it; null for manual coding.';
comment on column banking.bank_line.bank_rule_version is 'bank_rule.rule_version of bank_rule_id, kept for the audit trail.';
comment on column banking.bank_line.categorized_by is 'The user who coded it manually; null when a rule did.';
comment on column banking.bank_line.match_group_id is 'The live (PROPOSED or APPROVED) match group holding the line.';
comment on column banking.bank_line.auto_match_at is
    'Real time of the last auto-match attempt; a run covers lines not attempted since it started.';
comment on column banking.bank_line.version is 'Optimistic concurrency version.';

-- 5. Match items (append-only) ------------------------------------------------------------------------------------------
create table banking.match_item (
    id             uuid        primary key,
    tenant_id      uuid        not null references tenant (id) on delete cascade,
    entity_id      uuid        not null references legal_entity (id),
    match_group_id uuid        not null references banking.match_group (id),
    side           text        not null check (side in ('BANK_LINE', 'OPEN_ITEM')),
    bank_line_id   uuid        null references banking.bank_line (id),
    open_item_key  text        null check (open_item_key ~ '^[A-Z][A-Z0-9_]*:\S+$'),
    open_item_id   uuid        null,
    account_key    text        null check (account_key ~ '^[A-Z][A-Z0-9_]*$'),
    party_id       uuid        null references party (id),
    amount_minor   bigint      not null check (amount_minor <> 0),
    created_at     timestamptz not null default now(),
    constraint match_item_member_check check (
        (side = 'BANK_LINE' and bank_line_id is not null and open_item_key is null and account_key is null
            and open_item_id is null)
        or (side = 'OPEN_ITEM' and bank_line_id is null and open_item_key is not null and account_key is not null)),
    unique (match_group_id, bank_line_id),
    unique (match_group_id, account_key, open_item_key)
);
create index match_item_open_item_idx on banking.match_item (entity_id, open_item_key) where side = 'OPEN_ITEM';
create index match_item_bank_line_idx on banking.match_item (bank_line_id) where side = 'BANK_LINE';
select platform_enable_rls('banking.match_item');
select platform_enable_entity_rls('banking.match_item');
-- append-only: no UPDATE, no DELETE
grant select, insert on banking.match_item to mizan_app;

comment on table banking.match_item is
    'The members of a match group (append-only): its bank lines (BANK_LINE, the full line amount) and its allocations to '
    'ledger open items (OPEN_ITEM).';
comment on column banking.match_item.side is 'BANK_LINE or OPEN_ITEM.';
comment on column banking.match_item.bank_line_id is 'BANK_LINE: the bank line.';
comment on column banking.match_item.open_item_key is 'OPEN_ITEM: the ledger open-item key, e.g. REMIT:NILE:NE-20261104.';
comment on column banking.match_item.open_item_id is 'OPEN_ITEM: ledger.v_open_item.id when proposed (informational).';
comment on column banking.match_item.account_key is
    'OPEN_ITEM: ledger system key of the item''s account (REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE in R1).';
comment on column banking.match_item.party_id is 'OPEN_ITEM: the item''s party (the provider), when it has one.';
comment on column banking.match_item.amount_minor is
    'BANK_LINE: the line amount. OPEN_ITEM: the allocation, signed like the bank amount; the item balance becomes '
    'balance - allocation and never crosses zero.';

-- 6. Guards -------------------------------------------------------------------------------------------------------------
-- A match group proves at commit that it balances and that a live group owns exactly its lines. Raised as a named
-- check violation: these are programming errors, the application checks first and answers with a domain problem.
create or replace function banking.assert_match_group(gid uuid) returns void
    language plpgsql
    set search_path = pg_catalog, pg_temp
as
$fn$
declare
    g        record;
    bank_sum bigint;
    bank_n   bigint;
    item_sum bigint;
    item_n   bigint;
begin
    select mg.state, mg.amount_minor, mg.allocated_minor, mg.currency, mg.money_account_id
    into g
    from banking.match_group mg
    where mg.id = gid;
    if not found then
        return;
    end if;

    select coalesce(sum(mi.amount_minor) filter (where mi.side = 'BANK_LINE'), 0),
           count(*) filter (where mi.side = 'BANK_LINE'),
           coalesce(sum(mi.amount_minor) filter (where mi.side = 'OPEN_ITEM'), 0),
           count(*) filter (where mi.side = 'OPEN_ITEM')
    into bank_sum, bank_n, item_sum, item_n
    from banking.match_item mi
    where mi.match_group_id = gid;

    if bank_n = 0 or item_n = 0 or bank_sum <> g.amount_minor or item_sum <> g.allocated_minor then
        raise exception 'match group % does not balance', gid
            using errcode = '23514', constraint = 'match_group_balance_check', table = 'match_group',
                schema = 'banking';
    end if;

    if exists (select 1
               from banking.match_item mi
               join banking.bank_line bl on bl.id = mi.bank_line_id
               where mi.match_group_id = gid and mi.side = 'BANK_LINE'
                 and (mi.amount_minor <> bl.amount_minor or bl.currency <> g.currency
                      or bl.money_account_id <> g.money_account_id)) then
        raise exception 'match group % holds a bank line of another amount, currency or account', gid
            using errcode = '23514', constraint = 'match_group_line_check', table = 'match_group', schema = 'banking';
    end if;

    if g.state in ('PROPOSED', 'APPROVED') then
        if exists (select 1
                   from banking.match_item mi
                   join banking.bank_line bl on bl.id = mi.bank_line_id
                   where mi.match_group_id = gid and mi.side = 'BANK_LINE'
                     and (bl.match_group_id is distinct from gid
                          or bl.state <> all (case when g.state = 'PROPOSED' then array['PROPOSED']
                                                   else array['MATCHED', 'RECONCILED'] end))) then
            raise exception 'live match group % does not own its bank lines', gid
                using errcode = '23514', constraint = 'match_group_line_state_check', table = 'match_group',
                    schema = 'banking';
        end if;
    elsif exists (select 1 from banking.bank_line bl where bl.match_group_id = gid) then
        raise exception 'match group % is % but a bank line still points at it', gid, g.state
            using errcode = '23514', constraint = 'match_group_line_state_check', table = 'match_group',
                schema = 'banking';
    end if;
end
$fn$;
revoke execute on function banking.assert_match_group(uuid) from public;
grant execute on function banking.assert_match_group(uuid) to mizan_app;

create or replace function banking.match_group_check() returns trigger
    language plpgsql
    set search_path = pg_catalog, pg_temp
as
$fn$
begin
    if tg_table_name = 'match_item' then
        perform banking.assert_match_group(new.match_group_id);
    else
        perform banking.assert_match_group(new.id);
    end if;
    return null;
end
$fn$;
revoke execute on function banking.match_group_check() from public;

create constraint trigger match_group_balance
    after insert or update of state on banking.match_group
    deferrable initially deferred
    for each row execute function banking.match_group_check();
create constraint trigger match_item_balance
    after insert on banking.match_item
    deferrable initially deferred
    for each row execute function banking.match_group_check();

-- A bank line that points at a match group is one of its members; a line leaving a group leaves a group that is no
-- longer live.
create or replace function banking.bank_line_check() returns trigger
    language plpgsql
    set search_path = pg_catalog, pg_temp
as
$fn$
declare
    current_group uuid;
begin
    select bl.match_group_id into current_group from banking.bank_line bl where bl.id = new.id;
    if current_group is not null then
        if not exists (select 1
                       from banking.match_item mi
                       where mi.match_group_id = current_group and mi.bank_line_id = new.id) then
            raise exception 'bank line % points at match group % without being in it', new.id, current_group
                using errcode = '23514', constraint = 'bank_line_match_group_check', table = 'bank_line',
                    schema = 'banking';
        end if;
        perform banking.assert_match_group(current_group);
    end if;
    if tg_op = 'UPDATE' and old.match_group_id is not null and old.match_group_id is distinct from current_group then
        perform banking.assert_match_group(old.match_group_id);
    end if;
    return null;
end
$fn$;
revoke execute on function banking.bank_line_check() from public;

create constraint trigger bank_line_match_consistency
    after insert or update of state, match_group_id on banking.bank_line
    deferrable initially deferred
    for each row execute function banking.bank_line_check();

-- What a statement printed never changes; lines move only along the documented transitions.
create or replace function banking.bank_line_guard() returns trigger
    language plpgsql
    set search_path = pg_catalog, pg_temp
as
$fn$
begin
    if (new.id, new.tenant_id, new.entity_id, new.money_account_id, new.statement_id, new.statement_line_id,
        new.line_no, new.booking_date, new.value_date, new.amount_minor, new.currency, new.narration,
        new.narration_normalized, new.reference, new.reference_normalized, new.bank_reference, new.transaction_code,
        new.created_at)
        is distinct from
       (old.id, old.tenant_id, old.entity_id, old.money_account_id, old.statement_id, old.statement_line_id,
        old.line_no, old.booking_date, old.value_date, old.amount_minor, old.currency, old.narration,
        old.narration_normalized, old.reference, old.reference_normalized, old.bank_reference, old.transaction_code,
        old.created_at) then
        raise exception 'bank line % is a statement snapshot and cannot change', old.id using errcode = 'MZ008';
    end if;
    if old.state = 'CATEGORIZED'
        and (new.state, new.category, new.category_reference, new.bank_rule_id, new.bank_rule_version,
             new.categorized_by, new.categorized_at)
            is distinct from
            (old.state, old.category, old.category_reference, old.bank_rule_id, old.bank_rule_version,
             old.categorized_by, old.categorized_at) then
        raise exception 'bank line % is categorized', old.id using errcode = 'MZ008';
    end if;
    if new.state <> old.state and not (
        (old.state = 'UNMATCHED' and new.state in ('PROPOSED', 'CATEGORIZED'))
        or (old.state = 'PROPOSED' and new.state in ('MATCHED', 'UNMATCHED'))
        or (old.state = 'MATCHED' and new.state in ('RECONCILED', 'UNMATCHED'))) then
        raise exception 'bank line % cannot move from % to %', old.id, old.state, new.state
            using errcode = '23514', constraint = 'bank_line_transition_check', table = 'bank_line',
                schema = 'banking';
    end if;
    return new;
end
$fn$;
revoke execute on function banking.bank_line_guard() from public;
create trigger bank_line_guard
    before update on banking.bank_line
    for each row execute function banking.bank_line_guard();

-- What was proposed never changes; decisions are written once; states move only along the documented transitions.
create or replace function banking.match_group_guard() returns trigger
    language plpgsql
    set search_path = pg_catalog, pg_temp
as
$fn$
begin
    if (new.id, new.tenant_id, new.entity_id, new.money_account_id, new.actor_kind, new.strategy, new.rule_version,
        new.ambiguous, new.search_complete, new.alternatives, new.currency, new.amount_minor, new.allocated_minor,
        new.difference_minor, new.difference_account_key, new.tolerance_minor, new.value_date, new.evidence,
        new.signature, new.note, new.proposed_by, new.proposed_at, new.created_at)
        is distinct from
       (old.id, old.tenant_id, old.entity_id, old.money_account_id, old.actor_kind, old.strategy, old.rule_version,
        old.ambiguous, old.search_complete, old.alternatives, old.currency, old.amount_minor, old.allocated_minor,
        old.difference_minor, old.difference_account_key, old.tolerance_minor, old.value_date, old.evidence,
        old.signature, old.note, old.proposed_by, old.proposed_at, old.created_at) then
        raise exception 'match group % cannot change what it proposes', old.id using errcode = 'MZ008';
    end if;
    if (old.approval_request_id is not null and new.approval_request_id is distinct from old.approval_request_id)
        or (old.approved_at is not null and (new.approved_by, new.approved_at) is distinct from (old.approved_by, old.approved_at))
        or (old.rejected_at is not null
            and (new.rejected_by, new.rejected_at, new.rejection_reason)
                is distinct from (old.rejected_by, old.rejected_at, old.rejection_reason))
        or (old.reversed_at is not null
            and (new.reversed_by, new.reversed_at, new.reversal_reason)
                is distinct from (old.reversed_by, old.reversed_at, old.reversal_reason)) then
        raise exception 'match group % decisions are written once', old.id using errcode = 'MZ008';
    end if;
    if new.state <> old.state and not (
        (old.state = 'PROPOSED' and new.state in ('APPROVED', 'REJECTED'))
        or (old.state = 'APPROVED' and new.state = 'REVERSED')) then
        raise exception 'match group % cannot move from % to %', old.id, old.state, new.state
            using errcode = '23514', constraint = 'match_group_transition_check', table = 'match_group',
                schema = 'banking';
    end if;
    return new;
end
$fn$;
revoke execute on function banking.match_group_guard() from public;
create trigger match_group_guard
    before update on banking.match_group
    for each row execute function banking.match_group_guard();

-- A rule version is immutable once created; only its life cycle moves (DRAFT -> ACTIVE -> SUPERSEDED | RETIRED).
create or replace function banking.bank_rule_guard() returns trigger
    language plpgsql
    set search_path = pg_catalog, pg_temp
as
$fn$
begin
    if (new.id, new.tenant_id, new.entity_id, new.code, new.rule_version, new.name, new.priority, new.money_account_id,
        new.direction, new.narration_any, new.reference_prefix, new.amount_min_minor, new.amount_max_minor,
        new.category, new.transfer_reference_prefix, new.created_by, new.created_at)
        is distinct from
       (old.id, old.tenant_id, old.entity_id, old.code, old.rule_version, old.name, old.priority, old.money_account_id,
        old.direction, old.narration_any, old.reference_prefix, old.amount_min_minor, old.amount_max_minor,
        old.category, old.transfer_reference_prefix, old.created_by, old.created_at) then
        raise exception 'bank rule % version % is immutable; create a new version', old.code, old.rule_version
            using errcode = 'MZ008';
    end if;
    if new.state <> old.state and not (
        (old.state = 'DRAFT' and new.state = 'ACTIVE')
        or (old.state = 'ACTIVE' and new.state in ('SUPERSEDED', 'RETIRED'))) then
        raise exception 'bank rule % cannot move from % to %', old.id, old.state, new.state
            using errcode = '23514', constraint = 'bank_rule_transition_check', table = 'bank_rule',
                schema = 'banking';
    end if;
    return new;
end
$fn$;
revoke execute on function banking.bank_rule_guard() from public;
create trigger bank_rule_guard
    before update on banking.bank_rule
    for each row execute function banking.bank_rule_guard();

-- An account keeps its entity, kind and currency (its lines and journals depend on them).
create or replace function banking.money_account_guard() returns trigger
    language plpgsql
    set search_path = pg_catalog, pg_temp
as
$fn$
begin
    if (new.id, new.tenant_id, new.entity_id, new.kind, new.currency, new.created_at)
        is distinct from (old.id, old.tenant_id, old.entity_id, old.kind, old.currency, old.created_at) then
        raise exception 'money account % keeps its entity, kind and currency', old.code using errcode = 'MZ008';
    end if;
    return new;
end
$fn$;
revoke execute on function banking.money_account_guard() from public;
create trigger money_account_guard
    before update on banking.money_account
    for each row execute function banking.money_account_guard();

-- 7. Views (the SQL contract of SPEC 4.4; columns may be added, never renamed or dropped) -------------------------------
create view banking.v_money_account with (security_invoker = true) as
select m.id,
       m.tenant_id,
       m.entity_id,
       m.code,
       m.kind,
       m.name,
       m.bank_name,
       m.currency,
       m.iban_last4,
       m.ledger_account_id,
       m.opening_balance_minor,
       m.opening_date,
       -- additions beyond SPEC 4.4
       m.state,
       m.bank_party_id,
       m.account_ref,
       m.last_statement_id,
       m.last_statement_end_date,
       m.last_closing_balance_minor,
       m.statement_gap_minor
from banking.money_account m;
comment on view banking.v_money_account is 'Money accounts (SPEC 4.4).';

create view banking.v_bank_line with (security_invoker = true) as
select l.id,
       l.tenant_id,
       l.entity_id,
       l.money_account_id,
       l.statement_id,
       l.statement_line_id,
       l.value_date,
       l.booking_date,
       l.amount_minor,
       l.currency,
       l.narration,
       l.narration_normalized,
       l.reference,
       l.state,
       l.category,
       l.match_group_id,
       -- additions beyond SPEC 4.4
       l.line_no,
       l.reference_normalized,
       l.bank_reference,
       l.transaction_code,
       l.category_reference,
       l.bank_rule_id,
       l.bank_rule_version,
       l.categorized_at
from banking.bank_line l;
comment on view banking.v_bank_line is 'Bank lines and their matching state (SPEC 4.4).';

create view banking.v_match_group with (security_invoker = true) as
select g.id,
       g.tenant_id,
       g.entity_id,
       g.state,
       g.actor_kind,
       g.strategy,
       g.rule_version,
       g.ambiguous,
       g.proposed_by,
       g.approved_by,
       g.proposed_at,
       g.approved_at,
       g.amount_minor,
       g.difference_minor,
       -- additions beyond SPEC 4.4
       g.money_account_id,
       g.currency,
       g.value_date,
       g.allocated_minor,
       g.difference_account_key,
       g.tolerance_minor,
       g.search_complete,
       g.approval_request_id,
       g.rejected_by,
       g.rejected_at,
       g.reversed_by,
       g.reversed_at,
       g.claimed_by,
       g.claim_expires_at,
       g.version
from banking.match_group g;
comment on view banking.v_match_group is 'Match groups (SPEC 4.4).';

create view banking.v_match_item with (security_invoker = true) as
select i.match_group_id,
       i.tenant_id,
       i.entity_id,
       i.side,
       i.bank_line_id,
       i.open_item_key,
       i.amount_minor,
       -- additions beyond SPEC 4.4
       i.id,
       i.account_key,
       i.open_item_id,
       i.party_id
from banking.match_item i;
comment on view banking.v_match_item is 'Members of match groups: bank lines and open-item allocations (SPEC 4.4).';

-- One row per money account with its line counts per state, for the cockpit and the close checks.
create view banking.v_money_account_position with (security_invoker = true) as
select m.id                                                                  as money_account_id,
       m.tenant_id,
       m.entity_id,
       m.code,
       m.currency,
       m.state,
       m.last_statement_id,
       m.last_statement_end_date,
       m.last_closing_balance_minor,
       count(l.id) filter (where l.state = 'UNMATCHED')                     as unmatched_count,
       coalesce(sum(l.amount_minor) filter (where l.state = 'UNMATCHED'), 0) as unmatched_minor,
       count(l.id) filter (where l.state = 'PROPOSED')                      as proposed_count,
       coalesce(sum(l.amount_minor) filter (where l.state = 'PROPOSED'), 0)  as proposed_minor,
       count(l.id) filter (where l.state in ('MATCHED', 'RECONCILED'))      as matched_count,
       count(l.id) filter (where l.state = 'CATEGORIZED')                   as categorized_count,
       max(l.booking_date)                                                   as last_booking_date
from banking.money_account m
left join banking.bank_line l on l.money_account_id = m.id
group by m.id;
comment on view banking.v_money_account_position is
    'Per money account: last statement and the count and sum of its bank lines per state.';

grant select on banking.v_money_account, banking.v_bank_line, banking.v_match_group, banking.v_match_item,
    banking.v_money_account_position to mizan_app;

-- 8. Sandbox clone steps (banking ordinals 6000-6999; docs/spec/platform.md) --------------------------------------------
-- Run by platform_clone_tenant as the owner, with search_path public: the functions live in public and qualify the
-- banking tables. Every id is remapped with remap_id (other modules' ids too: they remap theirs the same way). Review
-- leases are not copied: a sandbox starts with an empty queue of claims.
create or replace function clone_banking_money_account(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into banking.money_account (id, tenant_id, entity_id, code, kind, name, bank_party_id, bank_name, currency,
                                       iban_last4, account_ref, ledger_account_id, opening_balance_minor, opening_date,
                                       state, last_statement_id, last_statement_end_date, last_closing_balance_minor,
                                       statement_gap_minor, version, created_at)
    select remap_id(m.id, target), target, remap_id(m.entity_id, target), m.code, m.kind, m.name,
           remap_id(m.bank_party_id, target), m.bank_name, m.currency, m.iban_last4, m.account_ref,
           remap_id(m.ledger_account_id, target), m.opening_balance_minor, m.opening_date, m.state,
           remap_id(m.last_statement_id, target), m.last_statement_end_date, m.last_closing_balance_minor,
           m.statement_gap_minor, m.version, m.created_at
    from banking.money_account m
    where m.tenant_id = seed;
end
$fn$;
revoke execute on function clone_banking_money_account(uuid, uuid) from public;

create or replace function clone_banking_bank_rule(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into banking.bank_rule (id, tenant_id, entity_id, code, rule_version, name, state, priority,
                                   money_account_id, direction, narration_any, reference_prefix, amount_min_minor,
                                   amount_max_minor, category, transfer_reference_prefix, created_by, activated_by,
                                   activated_at, superseded_at, version, created_at)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.code, r.rule_version, r.name, r.state,
           r.priority, remap_id(r.money_account_id, target), r.direction, r.narration_any, r.reference_prefix,
           r.amount_min_minor, r.amount_max_minor, r.category, r.transfer_reference_prefix,
           remap_id(r.created_by, target), remap_id(r.activated_by, target), r.activated_at, r.superseded_at,
           r.version, r.created_at
    from banking.bank_rule r
    where r.tenant_id = seed;
end
$fn$;
revoke execute on function clone_banking_bank_rule(uuid, uuid) from public;

create or replace function clone_banking_match_group(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into banking.match_group (id, tenant_id, entity_id, money_account_id, state, actor_kind, strategy,
                                     rule_version, ambiguous, search_complete, alternatives, currency, amount_minor,
                                     allocated_minor, difference_minor, difference_account_key, tolerance_minor,
                                     value_date, evidence, signature, note, proposed_by, proposed_at,
                                     approval_request_id, approved_by, approved_at, rejected_by, rejected_at,
                                     rejection_reason, reversed_by, reversed_at, reversal_reason, claimed_by,
                                     claim_expires_at, version, created_at)
    select remap_id(g.id, target), target, remap_id(g.entity_id, target), remap_id(g.money_account_id, target),
           g.state, g.actor_kind, g.strategy, g.rule_version, g.ambiguous, g.search_complete, g.alternatives,
           g.currency, g.amount_minor, g.allocated_minor, g.difference_minor, g.difference_account_key,
           g.tolerance_minor, g.value_date, g.evidence, g.signature, g.note, remap_id(g.proposed_by, target),
           g.proposed_at, remap_id(g.approval_request_id, target), remap_id(g.approved_by, target), g.approved_at,
           remap_id(g.rejected_by, target), g.rejected_at, g.rejection_reason, remap_id(g.reversed_by, target),
           g.reversed_at, g.reversal_reason, null, null, g.version, g.created_at
    from banking.match_group g
    where g.tenant_id = seed;
end
$fn$;
revoke execute on function clone_banking_match_group(uuid, uuid) from public;

create or replace function clone_banking_bank_line(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into banking.bank_line (id, tenant_id, entity_id, money_account_id, statement_id, statement_line_id, line_no,
                                   booking_date, value_date, amount_minor, currency, narration, narration_normalized,
                                   reference, reference_normalized, bank_reference, transaction_code, state, category,
                                   category_reference, bank_rule_id, bank_rule_version, categorized_by, categorized_at,
                                   match_group_id, auto_match_at, version, created_at)
    select remap_id(l.id, target), target, remap_id(l.entity_id, target), remap_id(l.money_account_id, target),
           remap_id(l.statement_id, target), remap_id(l.statement_line_id, target), l.line_no, l.booking_date,
           l.value_date, l.amount_minor, l.currency, l.narration, l.narration_normalized, l.reference,
           l.reference_normalized, l.bank_reference, l.transaction_code, l.state, l.category, l.category_reference,
           remap_id(l.bank_rule_id, target), l.bank_rule_version, remap_id(l.categorized_by, target), l.categorized_at,
           remap_id(l.match_group_id, target), l.auto_match_at, l.version, l.created_at
    from banking.bank_line l
    where l.tenant_id = seed;
end
$fn$;
revoke execute on function clone_banking_bank_line(uuid, uuid) from public;

create or replace function clone_banking_match_item(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into banking.match_item (id, tenant_id, entity_id, match_group_id, side, bank_line_id, open_item_key,
                                    open_item_id, account_key, party_id, amount_minor, created_at)
    select remap_id(i.id, target), target, remap_id(i.entity_id, target), remap_id(i.match_group_id, target), i.side,
           remap_id(i.bank_line_id, target), ledger_clone_remap_key(i.open_item_key, target), remap_id(i.open_item_id, target), i.account_key,
           remap_id(i.party_id, target), i.amount_minor, i.created_at
    from banking.match_item i
    where i.tenant_id = seed;
end
$fn$;
revoke execute on function clone_banking_match_item(uuid, uuid) from public;

insert into tenant_clone_step (ordinal, module, clone_fn)
values (6000, 'banking', 'clone_banking_money_account'),
       (6100, 'banking', 'clone_banking_bank_rule'),
       (6200, 'banking', 'clone_banking_match_group'),
       (6300, 'banking', 'clone_banking_bank_line'),
       (6400, 'banking', 'clone_banking_match_item');
