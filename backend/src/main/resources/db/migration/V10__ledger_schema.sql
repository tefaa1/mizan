-- V10: ledger module (lane A) - schema, tables, row level security and grants.
-- Design: docs/spec/ledger.md sections 3-6. Behaviour: PRODUCT.md 3 (module 1), 4.5-4.7, 8.5; contract: SPEC 4.3-4.4, 5.2.
--
-- Conventions of this schema:
--   * money is bigint minor units plus an ISO 4217 code; "signed" amounts are + = debit, - = credit;
--   * business dates are `date` in the entity's time zone and come from the caller (:today), never from the database clock;
--     timestamptz columns (created_at, closed_at, ...) are wall-clock times;
--   * every table has tenant_id (cascades with the tenant) and FORCE RLS; entity-owned tables also get the
--     RESTRICTIVE entity policy;
--   * foreign keys between ledger tables are NO ACTION and include entity_id, so a row can only reference rows of its
--     own legal entity (the composite keys "<table>_id_entity_key" exist for that);
--   * the posting invariants (balance, closed period, generation, reversal, append-only guards, numbering guard) are
--     statement-level triggers added in the build phase (V13, docs/spec/ledger.md 5); the constraints and named
--     constraints they rely on are created here.

create schema ledger;
comment on schema ledger is
    'Ledger module: chart of accounts, fiscal periods, FX rates, business events (the posting inbox), journals, postings, open items and frozen period balances.';

grant usage on schema ledger to mizan_app;
-- SELECT only by default (views included); each table below grants exactly the writes the application needs.
alter default privileges in schema ledger grant select on tables to mizan_app;

-- 1. Chart of accounts -------------------------------------------------------------------------------------------------
create table ledger.account
(
    id          uuid primary key,
    tenant_id   uuid        not null references tenant (id) on delete cascade,
    entity_id   uuid        not null references legal_entity (id),
    code        text        not null,                -- chart code, unique per entity ('1200')
    system_key  text,                                -- stable name posting rules use ('CASH_AT_COURIER'); null = no rule names it
    name_en     text        not null,
    name_ar     text        not null,
    type        text        not null,                -- ASSET, LIABILITY, EQUITY, INCOME, EXPENSE
    normal_side text        not null,                -- DEBIT or CREDIT: the side that increases the account
    is_control  boolean     not null default false,  -- subledger-controlled: every posting needs an open-item key
    parent_id   uuid,                                -- header account above this one (same entity); null at the top
    is_postable boolean     not null default true,   -- false for header (group) accounts, which never take postings
    currency    text,                                -- when set, the only transaction currency the account accepts
                                                     -- (per-currency trading accounts, foreign-currency bank accounts)
    exportable  boolean     not null default true,   -- false = never exported to the system of record (Opening balance clearing)
    is_active   boolean     not null default true,   -- inactive accounts keep their history; rules may not name them
    version     int         not null default 0,      -- optimistic concurrency (If-Match)
    created_at  timestamptz not null, -- wall-clock time, set by the service (AppClock.instant())
    constraint account_entity_code_key unique (entity_id, code),
    constraint account_entity_system_key_key unique (entity_id, system_key),
    constraint account_id_entity_key unique (id, entity_id),
    constraint account_parent_fkey foreign key (parent_id, entity_id) references ledger.account (id, entity_id),
    constraint account_type_check check (type in ('ASSET', 'LIABILITY', 'EQUITY', 'INCOME', 'EXPENSE')),
    constraint account_normal_side_check check (normal_side in ('DEBIT', 'CREDIT')),
    constraint account_code_check check (code ~ '^[0-9A-Z][0-9A-Z._-]{0,19}$'),
    constraint account_system_key_check check (system_key ~ '^[A-Z][A-Z0-9_]{1,63}$'),
    constraint account_currency_check check (currency ~ '^[A-Z]{3}$'),
    constraint account_header_check check (is_postable or not is_control),
    constraint account_parent_check check (parent_id <> id)
);
comment on table ledger.account is
    'Chart of accounts per legal entity (country-pack chart, EG in R1; docs/spec/ledger.md 7). code and system_key are stable; type, normal side, control flag and currency never change once created.';
create index account_parent_idx on ledger.account (parent_id);

-- 2. Fiscal periods ----------------------------------------------------------------------------------------------------
create table ledger.fiscal_period
(
    id             uuid primary key,
    tenant_id      uuid        not null references tenant (id) on delete cascade,
    entity_id      uuid        not null references legal_entity (id),
    code           text        not null,             -- 'OPENING' or 'yyyy-mm'
    kind           text        not null,             -- OPENING (the go-live period before the cut-over) or REGULAR (a calendar month)
    fiscal_year    int         not null,             -- year of the journal numbers of journals booked into the period
    start_date     date        not null,
    end_date       date        not null,             -- inclusive
    status         text        not null default 'OPEN', -- OPEN, SOFT_CLOSED, CLOSED, REOPENED (docs/spec/ledger.md 6.1)
    soft_closed_at timestamptz,
    soft_closed_by uuid references app_user (id),
    closed_at      timestamptz,                      -- wall-clock time of the latest close
    closed_by      uuid references app_user (id),
    reopened_at    timestamptz,
    reopened_by    uuid references app_user (id),
    close_count    int         not null default 0,   -- how many times the period was closed (reopen rule, invariant report)
    version        int         not null default 0,
    created_at     timestamptz not null, -- wall-clock time, set by the service (AppClock.instant())
    constraint fiscal_period_entity_code_key unique (entity_id, code),
    constraint fiscal_period_id_entity_key unique (id, entity_id),
    constraint fiscal_period_kind_check check (kind in ('OPENING', 'REGULAR')),
    constraint fiscal_period_status_check check (status in ('OPEN', 'SOFT_CLOSED', 'CLOSED', 'REOPENED')),
    constraint fiscal_period_dates_check check (start_date <= end_date),
    constraint fiscal_period_code_check check (
        (kind = 'OPENING' and code = 'OPENING')
            or (kind = 'REGULAR' and code ~ '^[0-9]{4}-(0[1-9]|1[0-2])$')),
    constraint fiscal_period_closed_check check (status <> 'CLOSED' or closed_at is not null),
    constraint fiscal_period_close_count_check check (close_count >= 0)
);
comment on table ledger.fiscal_period is
    'Accounting periods per entity: one OPENING period (go-live) and monthly REGULAR periods, non-overlapping (checked by the service and the invariant report). Postings into a CLOSED period are refused by the database (MZ001).';
create unique index fiscal_period_one_opening_idx on ledger.fiscal_period (entity_id) where kind = 'OPENING';
create index fiscal_period_entity_start_idx on ledger.fiscal_period (entity_id, start_date);

-- 3. FX rates (tenant-wide market data, append-only) -------------------------------------------------------------------
create table ledger.fx_rate
(
    id             uuid primary key,
    tenant_id      uuid           not null references tenant (id) on delete cascade,
    base_currency  text           not null,          -- one unit of this currency ...
    quote_currency text           not null,          -- ... costs `rate` units of this one (usually a functional currency)
    rate_date      date           not null,          -- business date the rate applies to
    kind           text           not null default 'SPOT', -- SPOT (daily), CLOSING (month end, revaluation), AVERAGE, DOCUMENT (given by one document)
    rate           numeric(24, 12) not null,
    source         text           not null,          -- 'CBE', 'MANUAL', 'BANK:PCB-EGP', 'SEED', 'DOC:<event key>'
    created_at     timestamptz    not null, -- wall-clock time, set by the service (AppClock.instant())
    constraint fx_rate_key unique (tenant_id, base_currency, quote_currency, rate_date, kind, source),
    constraint fx_rate_currencies_check check (base_currency ~ '^[A-Z]{3}$' and quote_currency ~ '^[A-Z]{3}$'
        and base_currency <> quote_currency),
    constraint fx_rate_kind_check check (kind in ('SPOT', 'CLOSING', 'AVERAGE', 'DOCUMENT')),
    constraint fx_rate_rate_check check (rate > 0)
);
comment on table ledger.fx_rate is
    'Exchange rates (append-only; a correction is a new row with another source). functional_minor = round_half_up(txn_minor * rate * 10^(functional digits - txn digits)).';
create index fx_rate_lookup_idx on ledger.fx_rate (tenant_id, base_currency, quote_currency, kind, rate_date desc);

-- 4. Business events: the transactional inbox of the posting worker (SPEC 4.3) -------------------------------------------
create table ledger.business_event
(
    id            uuid primary key,
    tenant_id     uuid        not null references tenant (id) on delete cascade,
    entity_id     uuid        not null references legal_entity (id),
    event_type    text        not null,              -- 'OrderDelivered', 'RemittanceVerified', ... (SPEC 4.3)
    event_key     text        not null,              -- idempotency key, '{Prefix}:{id}' ('OrderDelivered:<shipmentId>')
    document_date date        not null,              -- business date of the economic event; decides the period
    source_module text        not null,              -- producing module ('commerce', 'settlement', 'ledger', ...)
    source_type   text        not null,              -- producing aggregate ('shipment', 'statement', 'match_group', ...)
    source_id     uuid        not null,              -- id of that aggregate
    payload       jsonb       not null,              -- event members (SPEC 4.3); amounts in minor units
    status        text        not null default 'PENDING', -- PENDING, POSTED (journal written, or nothing to post), FAILED
    attempts      int         not null default 0,    -- posting attempts so far
    last_error    text,                              -- sanitized reason of the last failure ('no_rule: ...'), never SQL text
    posted_at     timestamptz,                       -- when the event reached POSTED
    created_at    timestamptz not null, -- wall-clock time, set by the service (AppClock.instant())
    constraint business_event_event_key_key unique (tenant_id, event_key),
    constraint business_event_id_entity_key unique (id, entity_id),
    constraint business_event_status_check check (status in ('PENDING', 'POSTED', 'FAILED')),
    constraint business_event_type_check check (event_type ~ '^[A-Z][A-Za-z0-9]{1,63}$'),
    constraint business_event_key_check check (event_key ~ '^[A-Z][A-Za-z0-9]*:[^[:space:]]+$' and length(event_key) <= 200),
    constraint business_event_module_check check (source_module ~ '^[a-z][a-z0-9]*$'),
    constraint business_event_payload_check check (jsonb_typeof(payload) = 'object'),
    constraint business_event_attempts_check check (attempts >= 0),
    constraint business_event_posted_check check ((status = 'POSTED') = (posted_at is not null))
);
comment on table ledger.business_event is
    'Business events submitted through BusinessEvents.submit (unique per tenant and event key, so a retry is a no-op) and drained by the posting worker (job ledger.post-events). Immutable except the processing columns.';
create index business_event_pending_idx on ledger.business_event (tenant_id, created_at, id) where status = 'PENDING';
create index business_event_list_idx on ledger.business_event (entity_id, created_at desc, id desc);
create index business_event_source_idx on ledger.business_event (entity_id, source_type, source_id);

-- 5. Journals (append-only; only the numbering columns are ever updated) -----------------------------------------------
create table ledger.journal
(
    id                  uuid primary key,
    tenant_id           uuid        not null references tenant (id) on delete cascade,
    entity_id           uuid        not null references legal_entity (id),
    period_id           uuid        not null,        -- period the journal is booked into (router: docs/spec/ledger.md 6.3)
    document_date       date        not null,        -- business date of the source document
    late                boolean     not null default false, -- booked into a later OPEN period because the document date's period was not OPEN
    original_period_id  uuid,                        -- the document date's period when late (null if none existed)
    kind                text        not null default 'RULE', -- RULE (from a business event), REVERSAL, ADJUSTMENT (manual, R2b)
    source_module       text        not null,        -- module of the source ('commerce', 'ledger', ...)
    source_type         text        not null,        -- source aggregate type ('shipment', 'repost', 'golive', ...)
    source_id           uuid,                        -- source aggregate id
    business_event_id   uuid,                        -- the event this journal posts (null for repost reversals and manual journals)
    generation          int,                         -- 1.. per business event; n+1 only after n is reversed (MZ005)
    reverses_journal_id uuid,                        -- the journal this one reverses; a journal is reversed at most once (MZ006)
    ruleset_id          uuid,                        -- posting.posting_ruleset that produced the lines (plain uuid: other module)
    ruleset_version     int,                         -- its version number
    rule_id             text,                        -- id of the rule inside the ruleset
    description         text        not null,
    number              text,                        -- '{entityCode}-{yyyy}-{seq:6}', gapless, assigned after commit
    number_year         int,                         -- yyyy of the number (the booking period's fiscal year)
    number_seq          int,                         -- seq of the number
    numbered_at         timestamptz,
    posted_by           uuid references app_user (id), -- user whose action posted it (the system user for jobs)
    created_at          timestamptz not null, -- wall-clock time, set by the service (AppClock.instant())
    constraint journal_event_generation_key unique (business_event_id, generation),
    constraint journal_reverses_journal_id_key unique (reverses_journal_id),
    constraint journal_entity_number_key unique (entity_id, number),
    constraint journal_entity_number_seq_key unique (entity_id, number_year, number_seq),
    constraint journal_id_entity_key unique (id, entity_id),
    -- target of the posting foreign key: a posting carries its journal's entity, period and document date
    constraint journal_posting_ref_key unique (id, entity_id, period_id, document_date),
    constraint journal_period_fkey foreign key (period_id, entity_id) references ledger.fiscal_period (id, entity_id),
    constraint journal_original_period_fkey foreign key (original_period_id, entity_id)
        references ledger.fiscal_period (id, entity_id),
    constraint journal_business_event_fkey foreign key (business_event_id, entity_id)
        references ledger.business_event (id, entity_id),
    constraint journal_reverses_fkey foreign key (reverses_journal_id, entity_id) references ledger.journal (id, entity_id),
    constraint journal_kind_check check (kind in ('RULE', 'REVERSAL', 'ADJUSTMENT')),
    constraint journal_generation_check check ((business_event_id is null) = (generation is null) and (generation is null or generation >= 1)),
    constraint journal_reversal_check check ((kind = 'REVERSAL') = (reverses_journal_id is not null) and reverses_journal_id <> id),
    constraint journal_late_check check (late or original_period_id is null),
    constraint journal_number_check check (
        (number is null and number_year is null and number_seq is null and numbered_at is null)
            or (number is not null and number_year is not null and number_seq >= 1 and numbered_at is not null)),
    constraint journal_ruleset_check check ((ruleset_id is null) = (ruleset_version is null))
);
comment on table ledger.journal is
    'Journals: append-only, corrected only by reversal (REVERSAL journals mirror the original with negated lines). One live journal per business event: UNIQUE (business_event_id, generation). Numbers are assigned after commit by the job ledger.number-journals.';
create index journal_list_idx on ledger.journal (entity_id, created_at desc, id desc);
create index journal_period_idx on ledger.journal (period_id);
create index journal_unnumbered_idx on ledger.journal (entity_id, created_at, id) where number is null;
create index journal_source_idx on ledger.journal (entity_id, source_type, source_id);

-- 6. Postings (append-only) ---------------------------------------------------------------------------------------------
create table ledger.posting
(
    id                      uuid primary key,
    tenant_id               uuid        not null references tenant (id) on delete cascade,
    entity_id               uuid        not null references legal_entity (id),
    journal_id              uuid        not null,
    line_no                 int         not null,    -- 1.. within the journal
    account_id              uuid        not null,
    txn_currency            text        not null,    -- transaction currency (ISO 4217)
    txn_amount_minor        bigint      not null,    -- signed, + = debit, in txn_currency minor units
    functional_amount_minor bigint      not null,    -- signed, in the entity's functional currency minor units
    fx_rate_id              uuid references ledger.fx_rate (id), -- rate used when txn_currency is not the functional currency
    open_item_key           text,                    -- 'PREFIX:value' (SHIPMENT:<awb>, REMIT:<statementKey>, ...); required on control accounts
    party_id                uuid references party (id), -- counterparty (provider, bank, supplier)
    line_kind               text        not null default 'NORMAL', -- NORMAL, REVALUATION, REALIZED_FX, FX_ROUNDING
    tax_code                text,                    -- tax.tax_code code of VAT lines ('EG-VAT-14'); plain text, other module
    memo                    text,
    document_date           date        not null,    -- = journal.document_date (enforced by the foreign key)
    period_id               uuid        not null,    -- = journal.period_id (enforced by the foreign key)
    created_at              timestamptz not null, -- wall-clock time, set by the service (AppClock.instant())
    constraint posting_journal_line_key unique (journal_id, line_no),
    constraint posting_journal_fkey foreign key (journal_id, entity_id, period_id, document_date)
        references ledger.journal (id, entity_id, period_id, document_date),
    constraint posting_account_fkey foreign key (account_id, entity_id) references ledger.account (id, entity_id),
    constraint posting_line_no_check check (line_no >= 1),
    constraint posting_currency_check check (txn_currency ~ '^[A-Z]{3}$'),
    constraint posting_line_kind_check check (line_kind in ('NORMAL', 'REVALUATION', 'REALIZED_FX', 'FX_ROUNDING')),
    constraint posting_nonzero_check check (txn_amount_minor <> 0 or functional_amount_minor <> 0),
    -- functional-only lines (zero transaction amount) exist only for the FX line kinds (PRODUCT 4.7)
    constraint posting_functional_only_check check (txn_amount_minor <> 0 or line_kind <> 'NORMAL'),
    constraint posting_sign_check check ((txn_amount_minor >= 0 and functional_amount_minor >= 0)
        or (txn_amount_minor <= 0 and functional_amount_minor <= 0)),
    constraint posting_open_item_key_check check (open_item_key ~ '^[A-Z][A-Z_]*:[^[:space:]]+$' and length(open_item_key) <= 200)
);
comment on table ledger.posting is
    'Journal lines. Inserted only by the posting service''s single set-based statement (all lines of a journal in one statement); both balance rules (functional and per transaction currency) are checked per journal by a statement-level trigger (MZ002).';
create index posting_account_date_idx on ledger.posting (entity_id, account_id, document_date, id);
create index posting_period_account_idx on ledger.posting (entity_id, period_id, account_id);
create index posting_open_item_idx on ledger.posting (entity_id, account_id, open_item_key) where open_item_key is not null;
create index posting_fx_rate_idx on ledger.posting (fx_rate_id) where fx_rate_id is not null;

-- 7. Open items (the subledger of control accounts) --------------------------------------------------------------------
create table ledger.open_item
(
    id                       uuid primary key,
    tenant_id                uuid        not null references tenant (id) on delete cascade,
    entity_id                uuid        not null references legal_entity (id),
    account_id               uuid        not null,
    item_key                 text        not null,   -- 'PREFIX:value', unique per account
    key_prefix               text generated always as (split_part(item_key, ':', 1)) stored, -- 'SHIPMENT', 'REMIT', ...
    side                     text        not null,   -- DEBIT or CREDIT: direction of the item's first movement, fixed
    currency                 text        not null,   -- transaction currency of every posting on the item
    balance_minor            bigint      not null,   -- signed, + = debit; never crosses zero relative to side (MZ003)
    functional_balance_minor bigint      not null,   -- signed balance in the functional currency
    original_minor           bigint      not null,   -- signed sum of the movements on the item's own side (what was opened)
    party_id                 uuid references party (id),
    opened_on                date        not null,   -- document date of the first movement
    last_movement_on         date        not null,   -- document date of the latest movement
    closed_on                date,                   -- document date the balance reached zero; null while open
    posting_count            int         not null default 0,
    version                  int         not null default 0,
    created_at               timestamptz not null, -- wall-clock time, set by the service (AppClock.instant())
    constraint open_item_account_key_key unique (entity_id, account_id, item_key),
    constraint open_item_id_entity_key unique (id, entity_id),
    constraint open_item_account_fkey foreign key (account_id, entity_id) references ledger.account (id, entity_id),
    constraint open_item_key_check check (item_key ~ '^[A-Z][A-Z_]*:[^[:space:]]+$' and length(item_key) <= 200),
    constraint open_item_currency_check check (currency ~ '^[A-Z]{3}$'),
    -- named in SPEC 2.5: maps to 409 open_item_would_cross_zero
    constraint open_item_side_check check (
        (side = 'DEBIT' and balance_minor >= 0 and original_minor >= 0)
            or (side = 'CREDIT' and balance_minor <= 0 and original_minor <= 0)),
    constraint open_item_original_check check (abs(balance_minor) <= abs(original_minor)),
    constraint open_item_closed_check check ((closed_on is null) = (balance_minor <> 0)),
    constraint open_item_dates_check check (opened_on <= last_movement_on)
);
comment on table ledger.open_item is
    'Open items of control accounts, maintained by the posting statement itself (data-modifying CTE, keys sorted): balance = sum of the item''s postings. Clearing never crosses zero (CHECK open_item_side_check).';
create index open_item_open_idx on ledger.open_item (entity_id, account_id, opened_on) where closed_on is null;
create index open_item_prefix_idx on ledger.open_item (entity_id, key_prefix, closed_on);
create index open_item_party_idx on ledger.open_item (entity_id, party_id) where party_id is not null;

-- 8. Frozen period balances ------------------------------------------------------------------------------------------
create table ledger.period_balance
(
    id                  uuid primary key,
    tenant_id           uuid        not null references tenant (id) on delete cascade,
    entity_id           uuid        not null references legal_entity (id),
    period_id           uuid        not null,
    account_id          uuid        not null,
    txn_currency        text        not null,
    txn_debit_minor     bigint      not null default 0, -- sum of positive transaction amounts of the period's postings
    txn_credit_minor    bigint      not null default 0, -- sum of negative transaction amounts, as a positive number
    debit_minor         bigint      not null default 0, -- functional currency, positive amounts
    credit_minor        bigint      not null default 0, -- functional currency, negative amounts as a positive number
    posting_count       bigint      not null default 0,
    computed_at         timestamptz not null, -- wall-clock time, set by the service (AppClock.instant())
    constraint period_balance_key unique (period_id, account_id, txn_currency),
    constraint period_balance_period_fkey foreign key (period_id, entity_id) references ledger.fiscal_period (id, entity_id),
    constraint period_balance_account_fkey foreign key (account_id, entity_id) references ledger.account (id, entity_id),
    constraint period_balance_amounts_check check (txn_debit_minor >= 0 and txn_credit_minor >= 0
        and debit_minor >= 0 and credit_minor >= 0 and posting_count >= 0)
);
comment on table ledger.period_balance is
    'Movements of a CLOSED period per account and transaction currency, frozen at close (recomputed when a REOPENED period closes again). fn_account_balances reads them instead of scanning postings.';

-- 9. Row level security ---------------------------------------------------------------------------------------------
select platform_enable_rls('ledger.account');
select platform_enable_entity_rls('ledger.account');
select platform_enable_rls('ledger.fiscal_period');
select platform_enable_entity_rls('ledger.fiscal_period');
select platform_enable_rls('ledger.fx_rate');
select platform_enable_rls('ledger.business_event');
select platform_enable_entity_rls('ledger.business_event');
select platform_enable_rls('ledger.journal');
select platform_enable_entity_rls('ledger.journal');
select platform_enable_rls('ledger.posting');
select platform_enable_entity_rls('ledger.posting');
select platform_enable_rls('ledger.open_item');
select platform_enable_entity_rls('ledger.open_item');
select platform_enable_rls('ledger.period_balance');
select platform_enable_entity_rls('ledger.period_balance');

-- 10. Grants: exactly the writes the application needs ----------------------------------------------------------------
-- (SELECT comes from the default privileges above; listed again for readability.)
grant select, insert on ledger.account to mizan_app;
grant update (system_key, name_en, name_ar, parent_id, is_postable, exportable, is_active, version)
    on ledger.account to mizan_app;
grant select, insert on ledger.fiscal_period to mizan_app;
grant update (status, soft_closed_at, soft_closed_by, closed_at, closed_by, reopened_at, reopened_by, close_count, version)
    on ledger.fiscal_period to mizan_app;
grant select, insert on ledger.fx_rate to mizan_app;                  -- append-only
grant select, insert on ledger.business_event to mizan_app;
grant update (status, attempts, last_error, posted_at) on ledger.business_event to mizan_app;
grant select, insert on ledger.journal to mizan_app;                  -- append-only except the numbering columns
grant update (number, number_year, number_seq, numbered_at) on ledger.journal to mizan_app;
grant select, insert on ledger.posting to mizan_app;                  -- append-only
grant select, insert on ledger.open_item to mizan_app;
grant update (balance_minor, functional_balance_minor, original_minor, party_id, last_movement_on, closed_on,
              posting_count, version) on ledger.open_item to mizan_app;
grant select, insert, update, delete on ledger.period_balance to mizan_app; -- derived: rebuilt when a period closes again
