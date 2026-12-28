-- V80: reporting (SPEC 5.8, docs/spec/reporting.md). No tables: SQL functions over the other modules' v_* views and
-- fn_* functions, and the view reporting.v_waterfall_check that ledger.fn_invariant_report() reads.
--
-- Rules of this schema:
--   * every function is SECURITY INVOKER (the default) and every view security_invoker, so RLS applies to the reader;
--   * function bodies are strings (not BEGIN ATOMIC): Postgres records no dependency on the views they read, so the
--     owning lanes can recreate their views;
--   * no database clock: business dates are parameters (:today from AppClock.today()).

create schema if not exists reporting;
comment on schema reporting is 'Reporting: cockpit, waterfall, aging, statements of account, exports (views only).';
grant usage on schema reporting to mizan_app;

-- 1. Aging bucket of a business-day age: 0 = 0-7, 1 = 8-14, 2 = 15-30, 3 = more than 30 ----------------------------------
create function reporting.fn_age_bucket(bd int) returns int
    language sql
    immutable
    parallel safe
as
$fn$
select width_bucket(coalesce(bd, 0), array [8, 15, 31])
$fn$;
comment on function reporting.fn_age_bucket(int) is
    'Aging bucket of a business-day age: 0 = 0-7, 1 = 8-14, 2 = 15-30, 3 = 30+ (width_bucket).';

-- 2. Classified flows on the courier accounts (CASH_AT_COURIER, REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE) ----------------
-- Window: postings with p_from <= document_date <= p_to (null = unbounded). Signs: + = debit. See reporting.md 3.
create function reporting.fn_courier_flows(p_entity uuid, p_from date, p_to date)
    returns table
            (
                collected_minor      bigint,
                exchanges_minor      bigint,
                return_pickups_minor bigint,
                opening_minor        bigint,
                fees_minor           bigint,
                s_bank_minor         bigint,
                banked_minor         bigint,
                s_recovery_minor     bigint,
                recovered_minor      bigint,
                written_off_minor    bigint,
                delta_minor          bigint,
                other_minor          bigint
            )
    language sql
    stable
as
$fn$
with s_acc as (select a.id, a.system_key
               from ledger.v_account a
               where a.entity_id = p_entity
                 and a.system_key in ('CASH_AT_COURIER', 'REMITTANCE_IN_TRANSIT', 'PROVIDER_PAYABLE')),
     bank_acc as (select distinct m.ledger_account_id as id
                  from banking.v_money_account m
                  where m.entity_id = p_entity
                    and m.ledger_account_id is not null),
     p as (select p.journal_id,
                  p.functional_amount_minor as amt,
                  p.open_item_key,
                  s.system_key              as s_key,
                  s.id is not null          as is_s,
                  b.id is not null          as is_bank
           from ledger.v_posting p
                    left join s_acc s on s.id = p.account_id
                    left join bank_acc b on b.id = p.account_id
           where p.entity_id = p_entity
             and (p_from is null or p.document_date >= p_from)
             and (p_to is null or p.document_date <= p_to)),
     j as (select j.id,
                  case coalesce(oe.event_type, e.event_type)
                      when 'OrderDelivered' then 'collected'
                      when 'PartialDelivery' then 'collected'
                      when 'RefusalFeeCollected' then 'collected'
                      when 'CashCollected' then 'collected'
                      when 'ExchangeDelivered' then 'exchanges'
                      when 'ReturnPickupRefundPaidByCourier' then 'return_pickups'
                      when 'GoLiveApproved' then 'opening'
                      when 'RemittanceVerified' then 'fees'
                      when 'StatementRevised' then 'fees'
                      when 'BankLineMatched' then 'bank'
                      when 'BankMatchReversed' then 'bank'
                      when 'ClaimRecovered' then 'recovery'
                      when 'WriteOffApproved' then 'write_off'
                      else 'other'
                      end as cls
           from ledger.v_journal j
                    left join ledger.v_business_event e on e.id = j.business_event_id
                    left join ledger.v_journal o on o.id = j.reverses_journal_id
                    left join ledger.v_business_event oe on oe.id = o.business_event_id
           where j.entity_id = p_entity
             and j.id in (select p.journal_id from p)),
     pj as (select p.*, j.cls
            from p
                     join j on j.id = p.journal_id),
     bank_j as (select pj.journal_id
                from pj
                where pj.cls = 'bank'
                group by pj.journal_id
                having bool_or(pj.is_s))
select coalesce(sum(amt) filter (where is_s and cls = 'collected'), 0)::bigint,
       coalesce(sum(amt) filter (where is_s and cls = 'exchanges'), 0)::bigint,
       coalesce(sum(amt) filter (where is_s and cls = 'return_pickups'), 0)::bigint,
       coalesce(sum(amt) filter (where is_s and cls = 'opening'), 0)::bigint,
       (-coalesce(sum(amt) filter (where is_s and cls = 'fees'), 0))::bigint,
       coalesce(sum(amt) filter (where is_s and cls = 'bank'), 0)::bigint,
       coalesce(sum(amt) filter (where cls = 'bank'
           and journal_id in (select bank_j.journal_id from bank_j)
           and (is_bank or (is_s and open_item_key ~ '^REMIT:[^:]+:(CN|CLAIM)-'))), 0)::bigint,
       coalesce(sum(amt) filter (where is_s and cls = 'recovery'), 0)::bigint,
       (-coalesce(sum(amt) filter (where cls = 'recovery' and s_key = 'CASH_AT_COURIER'), 0))::bigint,
       (-coalesce(sum(amt) filter (where is_s and cls = 'write_off'), 0))::bigint,
       coalesce(sum(amt) filter (where is_s), 0)::bigint,
       coalesce(sum(amt) filter (where is_s and cls = 'other'), 0)::bigint
from pj
$fn$;
comment on function reporting.fn_courier_flows(uuid, date, date) is
    'Flows on the courier accounts of an entity in a document-date window, classified by event type (reporting.md 3).';

-- 3. The waterfall of a window: total, components, bands (they sum to the total) and info rows -----------------------
create function reporting.fn_waterfall(p_entity uuid, p_from date, p_to date)
    returns table
            (
                sort         int,
                key          text,
                kind         text,
                amount_minor bigint
            )
    language sql
    stable
as
$fn$
with w as (select * from reporting.fn_courier_flows(p_entity, p_from, p_to)),
     bf as (select case
                       when p_from is null then 0::bigint
                       else (f.delta_minor - f.s_bank_minor
                           - f.s_recovery_minor - f.banked_minor - f.recovered_minor)::bigint
                       end as amount
            from reporting.fn_courier_flows(p_entity, null, p_from - 1) f),
     v as (select bf.amount                                                             as bf,
                  w.*,
                  (bf.amount + w.opening_minor + w.collected_minor + w.exchanges_minor
                      + w.return_pickups_minor)::bigint                                 as total,
                  (bf.amount + w.delta_minor - w.s_bank_minor
                      - w.s_recovery_minor - w.banked_minor - w.recovered_minor)::bigint as unexplained
           from w
                    cross join bf),
     transit as (select coalesce(sum(p.functional_amount_minor), 0)::bigint as amount
                 from ledger.v_posting p
                          join ledger.v_account a on a.id = p.account_id
                 where p.entity_id = p_entity
                   and a.system_key = 'REMITTANCE_IN_TRANSIT'
                   and (p_to is null or p.document_date <= p_to))
select x.sort, x.key, x.kind, x.amount_minor
from v
         cross join transit
         cross join lateral (values (0, 'total', 'TOTAL', v.total),
                                    (10, 'brought-forward', 'COMPONENT', v.bf),
                                    (11, 'opening', 'COMPONENT', v.opening_minor),
                                    (12, 'collected', 'COMPONENT', v.collected_minor),
                                    (13, 'exchanges', 'COMPONENT', v.exchanges_minor),
                                    (14, 'return-pickups', 'COMPONENT', v.return_pickups_minor),
                                    (20, 'exchanges', 'BAND', v.exchanges_minor),
                                    (21, 'return-pickups', 'BAND', v.return_pickups_minor),
                                    (22, 'exchange-netting', 'BAND',
                                     (-(v.exchanges_minor + v.return_pickups_minor))::bigint),
                                    (23, 'fees', 'BAND', v.fees_minor),
                                    (24, 'banked', 'BAND', v.banked_minor),
                                    (25, 'recovered', 'BAND', v.recovered_minor),
                                    (26, 'written-off', 'BAND', v.written_off_minor),
                                    (27, 'unexplained', 'BAND', v.unexplained),
                                    (30, 'remitted', 'INFO', (v.total - v.fees_minor)::bigint),
                                    (31, 'in-transit', 'INFO', transit.amount),
                                    (32, 'unclassified', 'INFO', v.other_minor))
    as x(sort, key, kind, amount_minor)
$fn$;
comment on function reporting.fn_waterfall(uuid, date, date) is
    'COD waterfall of an entity for a document-date window (null from = since the beginning, null to = unbounded): '
    'the BAND rows sum to the TOTAL row unless a courier posting is unclassified (reporting.md 3).';

-- 4. Waterfall checks: total minus the sum of the bands, to date and per fiscal period --------------------------------
create function reporting.fn_waterfall_checks(p_entity uuid)
    returns table
            (
                check_id         text,
                difference_minor bigint
            )
    language sql
    stable
as
$fn$
select 'waterfall:to-date',
       (sum(w.amount_minor) filter (where w.kind = 'TOTAL')
           - coalesce(sum(w.amount_minor) filter (where w.kind = 'BAND'), 0))::bigint
from reporting.fn_waterfall(p_entity, null, null) w
union all
select 'waterfall:' || fp.code,
       (select (sum(w.amount_minor) filter (where w.kind = 'TOTAL')
           - coalesce(sum(w.amount_minor) filter (where w.kind = 'BAND'), 0))::bigint
        from reporting.fn_waterfall(p_entity, fp.start_date, fp.end_date) w)
from ledger.v_fiscal_period fp
where fp.entity_id = p_entity
$fn$;
comment on function reporting.fn_waterfall_checks(uuid) is
    'Per window (to date, every fiscal period): the waterfall total minus the sum of its bands (0 = consistent).';

-- 5. The view the ledger's invariant report reads (check waterfall_bands_sum) -----------------------------------------
create view reporting.v_waterfall_check with (security_invoker = true) as
select e.tenant_id,
       e.id as entity_id,
       c.check_id,
       c.difference_minor
from legal_entity e
         cross join lateral reporting.fn_waterfall_checks(e.id) c;
comment on view reporting.v_waterfall_check is
    'COD waterfall consistency per entity and window: difference_minor = total - sum(bands), 0 when every courier '
    'posting is classified. Read by ledger.fn_invariant_report() (waterfall_bands_sum).';

grant select on reporting.v_waterfall_check to mizan_app;
