-- V19_5: ledger additions of R2b (docs/spec/r2b.md 11.1, 3.1). R1 columns first in every re-created view.
-- LED lane: fn_number_journals still has to set entity_seq (r2b 11.1); fn_invariant_report gains entity_seq_gapless and
-- frozen_balances_match.

alter table ledger.journal add column entity_seq bigint null;
create unique index journal_entity_seq_key on ledger.journal (entity_id, entity_seq) where entity_seq is not null;
grant update (entity_seq) on ledger.journal to mizan_app;

drop trigger journal_number_guard on ledger.journal;
create trigger journal_number_guard
    before update of number, number_year, number_seq, numbered_at, entity_seq
    on ledger.journal
    for each row
execute function ledger.trg_journal_number_guard();

alter table ledger.posting
    add column tax_role text null,
    add column tax_key  text null,
    add constraint posting_tax_role_check check (tax_role in ('BASE', 'TAX')),
    add constraint posting_tax_tag_check check ((tax_role is null) = (tax_key is null)
        and (tax_role is null or tax_code is not null)),
    add constraint posting_tax_key_check check (tax_key is null or length(tax_key) between 3 and 200);
create index posting_tax_idx on ledger.posting (entity_id, period_id) where tax_role is not null;

alter table ledger.account
    add column report_line text null,
    add column revalue     boolean not null default false,
    add constraint account_report_line_check check (report_line is null or report_line ~ '^(PL|BS)\.[A-Z_.]{2,40}$');
grant update (report_line, revalue) on ledger.account to mizan_app;

-- Views: R1 columns unchanged, new ones appended.
create or replace view ledger.v_account with (security_invoker = true) as
select a.tenant_id,
       a.entity_id,
       a.id,
       a.code,
       a.system_key,
       a.name_en,
       a.name_ar,
       a.type,
       a.normal_side,
       a.is_control,
       a.parent_id,
       a.is_postable,
       a.currency,
       a.exportable,
       a.is_active,
       a.report_line,
       a.revalue
from ledger.account a;

create or replace view ledger.v_fiscal_period with (security_invoker = true) as
select p.tenant_id,
       p.entity_id,
       p.id,
       p.code,
       p.kind,
       p.start_date,
       p.end_date,
       p.status,
       p.fiscal_year,
       p.closed_at,
       p.close_count,
       p.version,
       p.soft_closed_at,
       p.reopened_at,
       (p.status = 'CLOSED' and p.kind = 'REGULAR'
           and not exists (select 1
                           from ledger.fiscal_period l
                           where l.entity_id = p.entity_id
                             and l.kind = 'REGULAR'
                             and l.start_date > p.start_date
                             and l.status in ('SOFT_CLOSED', 'CLOSED', 'REOPENED'))) as is_latest_closed
from ledger.fiscal_period p;

create or replace view ledger.v_journal with (security_invoker = true) as
select j.tenant_id,
       j.entity_id,
       j.id,
       j.number,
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
       j.kind,
       j.original_period_id,
       j.ruleset_id,
       j.ruleset_version,
       j.rule_id,
       j.numbered_at,
       j.number_year,
       j.number_seq,
       j.entity_seq,
       op.code as original_period_code
from ledger.journal j
         join ledger.fiscal_period p on p.id = j.period_id
         left join ledger.journal r on r.reverses_journal_id = j.id
         left join ledger.fiscal_period op on op.id = j.original_period_id;

-- Postings tagged for the tax returns (the only tax read path, r2-integration 4.4).
create view ledger.v_tax_posting with (security_invoker = true) as
select p.tenant_id,
       p.entity_id,
       p.id                      as posting_id,
       p.journal_id,
       j.number                  as journal_number,
       j.entity_seq,
       j.kind                    as journal_kind,
       p.document_date,
       p.period_id,
       fp.code                   as period_code,
       fp.end_date               as period_end,
       p.account_id,
       a.code                    as account_code,
       a.system_key              as account_system_key,
       a.type                    as account_type,
       p.txn_currency,
       p.txn_amount_minor,
       p.functional_amount_minor,
       p.open_item_key,
       p.tax_code,
       p.tax_role,
       p.tax_key,
       j.source_module,
       j.source_type,
       j.source_id,
       j.business_event_id
from ledger.posting p
         join ledger.journal j on j.id = p.journal_id
         join ledger.account a on a.id = p.account_id
         join ledger.fiscal_period fp on fp.id = p.period_id
where p.tax_role is not null;
comment on view ledger.v_tax_posting is 'R2b: postings with a tax role (VAT and WHT returns).';

-- Functional movements per account of the REGULAR periods whose start lies between the two periods' starts.
create function ledger.fn_period_movements(entity uuid, from_period uuid, to_period uuid)
    returns table
            (
                account_id   uuid,
                account_code text,
                debit_minor  bigint,
                credit_minor bigint,
                net_minor    bigint
            )
    language sql
    stable
    security invoker
as
$fn$
select a.id,
       a.code,
       coalesce(sum(greatest(p.functional_amount_minor, 0)), 0)::bigint,
       coalesce(sum(greatest(-p.functional_amount_minor, 0)), 0)::bigint,
       coalesce(sum(p.functional_amount_minor), 0)::bigint
from ledger.posting p
         join ledger.fiscal_period fp on fp.id = p.period_id
         join ledger.account a on a.id = p.account_id
where p.entity_id = entity
  and fp.kind = 'REGULAR'
  and fp.start_date between (select f.start_date from ledger.fiscal_period f where f.id = from_period)
    and (select t.start_date from ledger.fiscal_period t where t.id = to_period)
group by a.id, a.code
$fn$;

-- Foreign-currency balances of revalued accounts over periods ending on or before as_of.
create function ledger.fn_fx_exposure(entity uuid, as_of date)
    returns table
            (
                account_id               uuid,
                account_code             text,
                account_system_key       text,
                txn_currency             text,
                txn_balance_minor        bigint,
                functional_balance_minor bigint
            )
    language sql
    stable
    security invoker
as
$fn$
select a.id,
       a.code,
       a.system_key,
       p.txn_currency,
       sum(p.txn_amount_minor)::bigint,
       sum(p.functional_amount_minor)::bigint
from ledger.posting p
         join ledger.account a on a.id = p.account_id
         join ledger.fiscal_period fp on fp.id = p.period_id
         join public.legal_entity e on e.id = p.entity_id
where p.entity_id = entity
  and a.revalue
  and p.txn_currency <> e.functional_currency
  and fp.end_date <= as_of
group by a.id, a.code, a.system_key, p.txn_currency
$fn$;

-- The target period of a manual (ADJUSTMENT) journal: the REGULAR period of the date when OPEN, SOFT_CLOSED or
-- REOPENED (read for share like the posting trigger); MZ001 when CLOSED; null when no REGULAR period covers the date.
create function ledger.fn_assert_period_accepts(entity uuid, document_date date) returns uuid
    language plpgsql
    volatile
    security invoker
as
$fn$
declare
    pid    uuid;
    status text;
begin
    select fp.id, fp.status into pid, status
    from ledger.fiscal_period fp
    where fp.entity_id = entity
      and fp.kind = 'REGULAR'
      and document_date between fp.start_date and fp.end_date
        for share;
    if pid is null then
        return null;
    end if;
    if status = 'CLOSED' then
        raise exception 'period % is closed', pid
            using errcode = 'MZ001', detail = json_build_object('periodId', pid)::text;
    end if;
    return pid;
end
$fn$;

create function ledger.fn_entity_seq_high_water(entity uuid) returns bigint
    language sql
    stable
    security invoker
as
$fn$
select coalesce(max(j.entity_seq), 0)::bigint from ledger.journal j where j.entity_id = entity
$fn$;

-- Clone steps carry the new columns.
create or replace function clone_ledger_account(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into ledger.account (id, tenant_id, entity_id, code, system_key, name_en, name_ar, type, normal_side,
                                is_control, parent_id, is_postable, currency, exportable, is_active, version, created_at,
                                report_line, revalue)
    select remap_id(a.id, target), target, remap_id(a.entity_id, target), a.code, a.system_key, a.name_en, a.name_ar,
           a.type, a.normal_side, a.is_control, remap_id(a.parent_id, target), a.is_postable, a.currency, a.exportable,
           a.is_active, a.version, a.created_at, a.report_line, a.revalue
    from ledger.account a
    where a.tenant_id = seed;
end
$fn$;

create or replace function clone_ledger_journal(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into ledger.journal (id, tenant_id, entity_id, period_id, document_date, late, original_period_id, kind,
                                source_module, source_type, source_id, business_event_id, generation,
                                reverses_journal_id, ruleset_id, ruleset_version, rule_id, description, number,
                                number_year, number_seq, numbered_at, posted_by, created_at, entity_seq)
    select remap_id(j.id, target), target, remap_id(j.entity_id, target), remap_id(j.period_id, target),
           j.document_date, j.late, remap_id(j.original_period_id, target), j.kind, j.source_module, j.source_type,
           remap_id(j.source_id, target), remap_id(j.business_event_id, target), j.generation,
           remap_id(j.reverses_journal_id, target), remap_id(j.ruleset_id, target), j.ruleset_version, j.rule_id,
           j.description, j.number, j.number_year, j.number_seq, j.numbered_at, remap_id(j.posted_by, target),
           j.created_at, j.entity_seq
    from ledger.journal j
    where j.tenant_id = seed;
end
$fn$;

create or replace function clone_ledger_posting(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into ledger.posting (id, tenant_id, entity_id, journal_id, line_no, account_id, txn_currency,
                                txn_amount_minor, functional_amount_minor, fx_rate_id, open_item_key, party_id,
                                line_kind, tax_code, memo, document_date, period_id, created_at, tax_role, tax_key)
    select remap_id(p.id, target), target, remap_id(p.entity_id, target), remap_id(p.journal_id, target), p.line_no,
           remap_id(p.account_id, target), p.txn_currency, p.txn_amount_minor, p.functional_amount_minor,
           remap_id(p.fx_rate_id, target), ledger_clone_remap_key(p.open_item_key, target), remap_id(p.party_id, target), p.line_kind, p.tax_code,
           p.memo, p.document_date, remap_id(p.period_id, target), p.created_at, p.tax_role,
           ledger_clone_remap_key(p.tax_key, target)
    from ledger.posting p
    where p.tenant_id = seed;
end
$fn$;

-- Views are read-only for the application (schema default privileges would grant writes on new views).
do $views$
declare
    v text;
begin
    for v in select format('%I.%I', schemaname, viewname) from pg_views where schemaname = 'ledger'
        loop
            execute format('revoke insert, update, delete, truncate on %s from mizan_app', v);
        end loop;
end
$views$;
