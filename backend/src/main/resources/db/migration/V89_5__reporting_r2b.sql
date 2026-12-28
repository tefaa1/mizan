-- V89_5: financial statements (docs/spec/r2b.md 3.4, 4.7, 11.8). Bodies by the REP lane.

-- The report line of an account: its own, else a fallback by type (flagged as unmapped by the service).
create function reporting.fn_line_of(report_line text, account_type text)
    returns text
    language sql
    immutable
as
$fn$
select coalesce(report_line, case account_type
                                 when 'ASSET' then 'BS.CA.OTHER'
                                 when 'LIABILITY' then 'BS.CL.OTHER'
                                 when 'EQUITY' then 'BS.EQ.CLEARING'
                                 when 'INCOME' then 'PL.REV.OTHER'
                                 else 'PL.OPEX.GENERAL' end)
$fn$;

-- Balance-sheet accounts per report line as of a date, natural sign (assets debit +, liabilities and equity credit +),
-- without the profit and loss roll-up.
create function reporting.fn_bs_raw(entity uuid, as_of date)
    returns table
            (
                report_line  text,
                amount_minor bigint
            )
    language sql
    stable
    security invoker
as
$fn$
select l.line,
       sum(case when l.line like 'BS.CA.%' or l.line like 'BS.NCA.%' then b.balance_minor
                else -b.balance_minor end)::bigint
from ledger.fn_account_balances(entity, as_of) b
         join ledger.v_account a on a.id = b.account_id
         cross join lateral (select reporting.fn_line_of(a.report_line, a.type) as line) l
where a.type in ('ASSET', 'LIABILITY', 'EQUITY')
group by l.line
$fn$;

-- Profit and loss accounts' cumulative result (credit +) as of a date.
create function reporting.fn_pl_cumulative(entity uuid, as_of date)
    returns bigint
    language sql
    stable
    security invoker
as
$fn$
select coalesce(-sum(b.balance_minor), 0)::bigint
from ledger.fn_account_balances(entity, as_of) b
         join ledger.v_account a on a.id = b.account_id
where a.type in ('INCOME', 'EXPENSE')
$fn$;

-- Profit and loss per report line over regular periods (revenue lines credit +, the other lines debit +).
create function reporting.fn_pl_lines(entity uuid, from_period uuid, to_period uuid)
    returns table
            (
                report_line  text,
                amount_minor bigint
            )
    language sql
    stable
    security invoker
as
$fn$
select l.line,
       sum(case when l.line like 'PL.REV.%' then -m.net_minor else m.net_minor end)::bigint
from ledger.fn_period_movements(entity, from_period, to_period) m
         join ledger.v_account a on a.id = m.account_id
         cross join lateral (select reporting.fn_line_of(a.report_line, a.type) as line) l
where a.type in ('INCOME', 'EXPENSE')
group by l.line
$fn$;

-- Amounts per report line of a statement. PL: from_period..to_period. BS: as of the end of to_period (from_period is
-- ignored), with BS.EQ.CURRENT_EARNINGS = result since the start of the fiscal year and earlier results in
-- BS.EQ.RETAINED. CF: indirect method of r2b 4.7 between the end of the period before from_period and the end of
-- to_period; CF.UNRECONCILED = CF.NET minus the change of cash (0 expected).
create function reporting.fn_statement_amounts(entity uuid, statement text, from_period uuid, to_period uuid)
    returns table
            (
                report_line  text,
                amount_minor bigint
            )
    language plpgsql
    stable
    security invoker
as
$fn$
declare
    v_to_start   date;
    v_to_end     date;
    v_from_start date;
    v_fy_start   date;
    v_open       date;
    v_ni         bigint;
    v_dep        bigint;
    v_fx         bigint;
    v_net        bigint;
    v_cash_open  bigint;
    v_cash_close bigint;
begin
    select fp.start_date, fp.end_date into v_to_start, v_to_end
    from ledger.v_fiscal_period fp
    where fp.id = to_period and fp.entity_id = entity;
    if v_to_end is null then
        return;
    end if;
    if statement = 'PL' then
        return query select x.report_line, x.amount_minor
                     from reporting.fn_pl_lines(entity, coalesce(from_period, to_period), to_period) x;
        return;
    end if;
    if statement = 'BS' then
        select min(fp.start_date) into v_fy_start
        from ledger.v_fiscal_period fp
        where fp.entity_id = entity
          and fp.kind = 'REGULAR'
          and fp.fiscal_year = (select f.fiscal_year from ledger.v_fiscal_period f where f.id = to_period);
        v_fy_start := coalesce(v_fy_start, v_to_start);
        return query
            with raw as (select r.report_line, r.amount_minor from reporting.fn_bs_raw(entity, v_to_end) r),
                 prior as (select reporting.fn_pl_cumulative(entity, v_fy_start - 1) as amount),
                 cur as (select reporting.fn_pl_cumulative(entity, v_to_end) - prior.amount as amount from prior)
            select coalesce(r.report_line, 'BS.EQ.RETAINED'),
                   (coalesce(r.amount_minor, 0)
                       + case when coalesce(r.report_line, 'BS.EQ.RETAINED') = 'BS.EQ.RETAINED'
                                  then (select prior.amount from prior) else 0 end)::bigint
            from raw r
                     full join (select 'BS.EQ.RETAINED'::text as report_line) re on re.report_line = r.report_line
            union all
            select 'BS.EQ.CURRENT_EARNINGS', cur.amount
            from cur;
        return;
    end if;
    if statement = 'CF' then
        select fp.start_date into v_from_start
        from ledger.v_fiscal_period fp
        where fp.id = coalesce(from_period, to_period) and fp.entity_id = entity;
        v_open := v_from_start - 1;
        select coalesce(sum(x.amount_minor) filter (where x.report_line like 'PL.REV.%'), 0)
                   - coalesce(sum(x.amount_minor) filter (where x.report_line not like 'PL.REV.%'), 0)
        into v_ni
        from reporting.fn_pl_lines(entity, coalesce(from_period, to_period), to_period) x;
        select coalesce(sum(m.net_minor) filter (where a.system_key = 'DEPRECIATION_EXPENSE'
                                                     or a.report_line = 'PL.OPEX.DEPRECIATION'), 0),
               coalesce(sum(m.net_minor) filter (where a.system_key = 'UNREALIZED_FX'), 0)
        into v_dep, v_fx
        from ledger.fn_period_movements(entity, coalesce(from_period, to_period), to_period) m
                 join ledger.v_account a on a.id = m.account_id;
        return query
            with o as (select r.report_line, r.amount_minor from reporting.fn_bs_raw(entity, v_open) r),
                 c as (select r.report_line, r.amount_minor from reporting.fn_bs_raw(entity, v_to_end) r),
                 d as (select coalesce(c.report_line, o.report_line)                      as line,
                              coalesce(c.amount_minor, 0) - coalesce(o.amount_minor, 0)   as delta,
                              coalesce(o.amount_minor, 0)                                 as opening,
                              coalesce(c.amount_minor, 0)                                 as closing
                       from c
                                full join o on o.report_line = c.report_line),
                 lines as (select 'CF.OP.NET_INCOME'::text as line, v_ni as amount
                           union all
                           select 'CF.OP.DEPRECIATION', v_dep
                           union all
                           select 'CF.OP.FX_UNREALIZED', v_fx
                           union all
                           select 'CF.OP.WC.COURIER', -coalesce(sum(d.delta) filter (where d.line = 'BS.CA.COURIER'), 0)
                           from d
                           union all
                           select 'CF.OP.WC.INVENTORY',
                                  -coalesce(sum(d.delta) filter (where d.line = 'BS.CA.INVENTORY'), 0)
                           from d
                           union all
                           select 'CF.OP.WC.TAX', coalesce(sum(d.delta) filter (where d.line = 'BS.CL.TAX'), 0)
                               - coalesce(sum(d.delta) filter (where d.line = 'BS.CA.TAX'), 0)
                           from d
                           union all
                           select 'CF.OP.WC.PAYABLES', coalesce(sum(d.delta) filter (where d.line = 'BS.CL.PAYABLES'), 0)
                           from d
                           union all
                           select 'CF.OP.WC.ACCRUALS', coalesce(sum(d.delta) filter (where d.line = 'BS.CL.ACCRUALS'), 0)
                           from d
                           union all
                           select 'CF.OP.WC.DEPOSITS', coalesce(sum(d.delta) filter (where d.line = 'BS.CL.DEPOSITS'), 0)
                           from d
                           union all
                           select 'CF.OP.WC.OTHER',
                                  coalesce(sum(d.delta) filter (where d.line in ('BS.CL.OTHER', 'BS.EQ.CLEARING')), 0)
                                      - coalesce(sum(d.delta) filter (where d.line = 'BS.CA.OTHER'), 0) - v_fx
                           from d
                           union all
                           select 'CF.INV.EQUIPMENT',
                                  -coalesce(sum(d.delta) filter (where d.line = 'BS.NCA.EQUIPMENT'), 0) - v_dep
                           from d
                           union all
                           select 'CF.FIN.EQUITY',
                                  coalesce(sum(d.delta) filter (where d.line in ('BS.EQ.CAPITAL', 'BS.EQ.RETAINED')), 0)
                           from d
                           union all
                           select 'CF.CASH.OPENING', coalesce(sum(d.opening) filter (where d.line = 'BS.CA.CASH'), 0)
                           from d
                           union all
                           select 'CF.CASH.CLOSING', coalesce(sum(d.closing) filter (where d.line = 'BS.CA.CASH'), 0)
                           from d),
                 net as (select sum(l.amount)::bigint as amount
                         from lines l
                         where l.line like 'CF.OP.%' or l.line like 'CF.INV.%' or l.line like 'CF.FIN.%')
            select l.line, l.amount::bigint
            from lines l
            union all
            select 'CF.NET', net.amount
            from net
            union all
            select 'CF.UNRECONCILED',
                   (net.amount - ((select l.amount from lines l where l.line = 'CF.CASH.CLOSING')
                       - (select l.amount from lines l where l.line = 'CF.CASH.OPENING')))::bigint
            from net;
        return;
    end if;
end
$fn$;

create view reporting.v_report_line_account with (security_invoker = true) as
select a.tenant_id,
       a.entity_id,
       a.id   as account_id,
       a.code as account_code,
       a.name_en,
       a.name_ar,
       a.report_line
from ledger.v_account a
where a.report_line is not null;

grant select on reporting.v_report_line_account to mizan_app;

-- Views are read-only for the application (schema default privileges would grant writes on new views).
do $views$
declare
    v text;
begin
    for v in select format('%I.%I', schemaname, viewname) from pg_views where schemaname = 'reporting'
        loop
            execute format('revoke insert, update, delete, truncate on %s from mizan_app', v);
        end loop;
end
$views$;
