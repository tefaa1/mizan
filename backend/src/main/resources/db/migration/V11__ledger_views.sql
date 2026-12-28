-- V11: ledger SQL contract (SPEC 4.4): the v_* views other modules read and fn_account_balances.
-- Every view runs as the caller (security_invoker), so RLS applies to the reading role. Columns may be added later,
-- never renamed or dropped within a release. The SPEC columns come first (after tenant_id/entity_id), extras after.

-- Chart of accounts.
create view ledger.v_account with (security_invoker = true) as
select a.tenant_id,
       a.entity_id,
       a.id,
       a.code,
       a.system_key,
       a.name_en,
       a.name_ar,
       a.type,          -- ASSET, LIABILITY, EQUITY, INCOME, EXPENSE
       a.normal_side,   -- DEBIT, CREDIT
       a.is_control,    -- postings need an open-item key
       a.parent_id,
       a.is_postable,
       -- extras
       a.currency,      -- null = any transaction currency
       a.exportable,    -- false = never exported to the system of record
       a.is_active
from ledger.account a;
comment on view ledger.v_account is 'SPEC 4.4: chart of accounts per entity.';

-- Fiscal periods.
create view ledger.v_fiscal_period with (security_invoker = true) as
select p.tenant_id,
       p.entity_id,
       p.id,
       p.code,          -- 'OPENING' or 'yyyy-mm'
       p.kind,          -- OPENING, REGULAR
       p.start_date,
       p.end_date,
       p.status,        -- OPEN, SOFT_CLOSED, CLOSED, REOPENED
       -- extras
       p.fiscal_year,
       p.closed_at,
       p.close_count
from ledger.fiscal_period p;
comment on view ledger.v_fiscal_period is 'SPEC 4.4: accounting periods per entity.';

-- Journals, with the period code and the reversing journal (a journal is reversed at most once).
create view ledger.v_journal with (security_invoker = true) as
select j.tenant_id,
       j.entity_id,
       j.id,
       j.number,                         -- null until the numbering job ran
       j.document_date,
       j.period_id,
       p.code as period_code,
       j.late,
       j.source_module,
       j.source_type,
       j.source_id,
       j.business_event_id,
       j.generation,
       j.reverses_journal_id,
       r.id   as reversed_by_journal_id,
       j.description,
       j.created_at,
       -- extras
       j.kind,                           -- RULE, REVERSAL, ADJUSTMENT
       j.original_period_id,             -- the document date's period when late
       j.ruleset_id,
       j.ruleset_version,
       j.rule_id,
       j.numbered_at
from ledger.journal j
         join ledger.fiscal_period p on p.id = j.period_id
         left join ledger.journal r on r.reverses_journal_id = j.id;
comment on view ledger.v_journal is 'SPEC 4.4: journals with period code and reversal links.';

-- Postings, with the account code.
create view ledger.v_posting with (security_invoker = true) as
select p.tenant_id,
       p.entity_id,
       p.id,
       p.journal_id,
       p.line_no,
       p.account_id,
       a.code as account_code,
       p.txn_currency,
       p.txn_amount_minor,               -- signed, + = debit
       p.functional_amount_minor,        -- signed, functional currency
       p.open_item_key,
       p.document_date,
       p.period_id,
       -- extras
       a.system_key as account_system_key,
       p.fx_rate_id,
       p.party_id,
       p.line_kind,                      -- NORMAL, REVALUATION, REALIZED_FX, FX_ROUNDING
       p.tax_code,
       p.memo
from ledger.posting p
         join ledger.account a on a.id = p.account_id;
comment on view ledger.v_posting is 'SPEC 4.4: journal lines with account codes.';

-- Open items of control accounts.
create view ledger.v_open_item with (security_invoker = true) as
select o.tenant_id,
       o.entity_id,
       o.id,
       o.account_id,
       a.code       as account_code,
       a.system_key as account_system_key,
       o.item_key,
       o.key_prefix,                     -- 'SHIPMENT', 'REMIT', 'PROVIDER_AP', 'OVERPAY', 'FEEINV', 'XFER'
       o.side,                           -- DEBIT, CREDIT
       o.balance_minor,                  -- signed, + = debit; 0 when closed
       o.original_minor,                 -- signed, what was opened (movements on the item's side)
       o.currency,
       o.party_id,
       o.opened_on,
       o.last_movement_on,
       o.closed_on,
       -- extras
       o.functional_balance_minor,
       o.posting_count
from ledger.open_item o
         join ledger.account a on a.id = o.account_id;
comment on view ledger.v_open_item is 'SPEC 4.4: open items (balance = sum of the item''s postings).';

-- Business events with the journal of their latest generation (live or reversed; null = nothing posted yet).
create view ledger.v_business_event with (security_invoker = true) as
select e.tenant_id,
       e.entity_id,
       e.id,
       e.event_type,
       e.event_key,
       e.document_date,
       e.source_module,
       e.source_type,
       e.source_id,
       e.status,                         -- PENDING, POSTED, FAILED
       e.attempts,
       e.last_error,
       (select j.id
        from ledger.journal j
        where j.business_event_id = e.id
        order by j.generation desc
        limit 1) as journal_id,
       e.created_at,
       -- extras
       e.posted_at,
       e.payload
from ledger.business_event e;
comment on view ledger.v_business_event is 'SPEC 4.4: business events and their posting status.';

-- Exchange rates (tenant-wide).
create view ledger.v_fx_rate with (security_invoker = true) as
select r.tenant_id,
       r.id,
       r.base_currency,
       r.quote_currency,
       r.rate_date,
       r.kind,                           -- SPOT, CLOSING, AVERAGE, DOCUMENT
       r.rate,
       r.source
from ledger.fx_rate r;
comment on view ledger.v_fx_rate is 'Exchange rates recorded per tenant (treasury group tile, foreign-currency postings).';

-- Account balances of one entity as of a business date, in the functional currency (SPEC 4.4): frozen period balances
-- of CLOSED periods that end on or before as_of, plus the live postings of every other period that starts on or before
-- as_of (all of them when the period ended by as_of, else those with a document date on or before as_of). One row per
-- postable account of the entity (zeros included). SECURITY INVOKER (the default): RLS applies.
create function ledger.fn_account_balances(entity uuid, as_of date)
    returns table
            (
                account_id         uuid,
                account_code       text,
                debit_minor        bigint,
                credit_minor       bigint,
                balance_minor      bigint,
                tenant_id          uuid,
                entity_id          uuid,
                account_system_key text
            )
    language sql
    stable
as
$fn$
with frozen as (select pb.account_id,
                       sum(pb.debit_minor)  as debit_minor,
                       sum(pb.credit_minor) as credit_minor
                from ledger.period_balance pb
                         join ledger.fiscal_period fp on fp.id = pb.period_id
                where pb.entity_id = entity
                  and fp.status = 'CLOSED'
                  and fp.end_date <= as_of
                group by pb.account_id),
     live as (select p.account_id,
                     sum(greatest(p.functional_amount_minor, 0))  as debit_minor,
                     sum(greatest(-p.functional_amount_minor, 0)) as credit_minor
              from ledger.posting p
                       join ledger.fiscal_period fp on fp.id = p.period_id
              where p.entity_id = entity
                and fp.start_date <= as_of
                and not (fp.status = 'CLOSED' and fp.end_date <= as_of)
                and (fp.end_date <= as_of or p.document_date <= as_of)
              group by p.account_id)
select a.id,
       a.code,
       (coalesce(f.debit_minor, 0) + coalesce(l.debit_minor, 0))::bigint,
       (coalesce(f.credit_minor, 0) + coalesce(l.credit_minor, 0))::bigint,
       (coalesce(f.debit_minor, 0) + coalesce(l.debit_minor, 0)
           - coalesce(f.credit_minor, 0) - coalesce(l.credit_minor, 0))::bigint,
       a.tenant_id,
       a.entity_id,
       a.system_key
from ledger.account a
         left join frozen f on f.account_id = a.id
         left join live l on l.account_id = a.id
where a.entity_id = entity
  and a.is_postable
$fn$;
comment on function ledger.fn_account_balances(uuid, date) is
    'SPEC 4.4: balances per postable account of an entity as of a business date (functional currency, + = debit).';
