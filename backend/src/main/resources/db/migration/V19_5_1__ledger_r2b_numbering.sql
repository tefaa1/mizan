-- V19_5_1: second R2b ledger file (LED lane; r2b 11.1, r2-integration M2).
--   * fn_number_journals also sets journal.entity_seq: gapless per entity across years, in (created_at, id) order.
--   * trg_posting_after_insert: a functional-only REVALUATION line (FxRevalued, r2b 4.2) may sit on a control account
--     without an open-item key; month-end revaluation is per account and reversed on day 1, so open items keep their
--     carrying amounts (decision recorded in docs/spec/r2-led-notes.md).
--   * fn_invariant_report gains entity_seq_gapless and frozen_balances_match (the R1 body is kept as
--     fn_invariant_report_r1 and the new function returns its rows first).

create or replace function ledger.trg_posting_after_insert() returns trigger
    language plpgsql
    security invoker
    set search_path = ledger, public, pg_temp
as
$fn$
declare
    v_journal uuid;
    v_period  uuid;
    v_rule    text;
begin
    -- 1. Immutable journals (MZ008): all lines of a journal arrive in one statement.
    select n.journal_id
    into v_journal
    from (select r.journal_id, count(*) as cnt from new_rows r group by r.journal_id) n
             cross join lateral (select count(*) as total from ledger.posting p where p.journal_id = n.journal_id) t
    where t.total <> n.cnt
    limit 1;
    if found then
        raise exception 'journal lines are immutable: journal % already has lines', v_journal
            using errcode = 'MZ008', detail = json_build_object('journalId', v_journal)::text;
    end if;

    -- 2. Balance (MZ002): zero in the functional currency and zero per transaction currency.
    select x.journal_id
    into v_journal
    from (select r.journal_id
          from new_rows r
          group by r.journal_id
          having sum(r.functional_amount_minor) <> 0
          union all
          select r.journal_id
          from new_rows r
          group by r.journal_id, r.txn_currency
          having sum(r.txn_amount_minor) <> 0) x
    limit 1;
    if found then
        raise exception 'journal % does not balance', v_journal
            using errcode = 'MZ002', detail = json_build_object('journalId', v_journal)::text;
    end if;

    -- 3. The period accepts the journal (MZ001). The periods are locked first, so a concurrent close (FOR UPDATE)
    --    either waits for this transaction or is seen by it.
    perform 1
    from ledger.fiscal_period fp
    where fp.id in (select distinct r.period_id from new_rows r)
    order by fp.id
    for share;
    select fp.id
    into v_period
    from (select distinct r.journal_id, r.period_id from new_rows r) n
             join ledger.fiscal_period fp on fp.id = n.period_id
             join ledger.journal j on j.id = n.journal_id
    where fp.status = 'CLOSED'
       or (fp.status = 'SOFT_CLOSED' and j.kind <> 'ADJUSTMENT')
    limit 1;
    if found then
        raise exception 'period % does not accept the journal', v_period
            using errcode = 'MZ001', detail = json_build_object('periodId', v_period)::text;
    end if;

    -- 4. Account rules (backstops: the posting service validates first).
    select case
               when not a.is_postable then 'posting_account_header'
               when a.is_control and r.open_item_key is null and r.line_kind <> 'REVALUATION'
                   then 'posting_control_account_key'
               when not a.is_control and r.open_item_key is not null then 'posting_key_on_plain_account'
               else 'posting_account_currency'
               end
    into v_rule
    from new_rows r
             join ledger.account a on a.id = r.account_id
    where not a.is_postable
       or (a.is_control and r.open_item_key is null and r.line_kind <> 'REVALUATION')
       or (not a.is_control and r.open_item_key is not null)
       or (a.currency is not null and a.currency <> r.txn_currency)
    limit 1;
    if found then
        raise exception 'posting violates %', v_rule
            using errcode = 'check_violation', constraint = v_rule, table = 'posting', schema = 'ledger';
    end if;

    -- 5. Functional currency (ADR-002): a line in the entity's functional currency carries the same amount twice.
    select r.journal_id
    into v_journal
    from new_rows r
             join public.legal_entity le on le.id = r.entity_id
    where r.txn_currency = le.functional_currency
      and r.txn_amount_minor <> r.functional_amount_minor
    limit 1;
    if found then
        raise exception 'journal % has a functional-currency line with two different amounts', v_journal
            using errcode = 'check_violation', constraint = 'posting_functional_currency', table = 'posting',
                schema = 'ledger';
    end if;

    return null;
end
$fn$;


create or replace function ledger.fn_number_journals(p_entity uuid, p_numbered_at timestamptz) returns integer
    language plpgsql
    security invoker
    set search_path = ledger, public, pg_temp
as
$fn$
declare
    n integer;
begin
    with todo as (select j.id,
                         fp.fiscal_year                                                                as yr,
                         row_number() over (partition by fp.fiscal_year order by j.created_at, j.id) as rn,
                         row_number() over (order by j.created_at, j.id)                             as en
                  from ledger.journal j
                           join ledger.fiscal_period fp on fp.id = j.period_id
                  where j.entity_id = p_entity
                    and j.number is null),
         high as (select y.yr,
                         coalesce((select max(j.number_seq)
                                   from ledger.journal j
                                   where j.entity_id = p_entity
                                     and j.number_year = y.yr), 0) as seq
                  from (select distinct t.yr from todo t) y),
         ehigh as (select coalesce(max(j.entity_seq), 0) as seq from ledger.journal j where j.entity_id = p_entity)
    update ledger.journal j
    set number      = le.code || '-' || t.yr || '-'
        || lpad((h.seq + t.rn)::text, greatest(6, length((h.seq + t.rn)::text)), '0'),
        number_year = t.yr,
        number_seq  = h.seq + t.rn,
        numbered_at = p_numbered_at,
        entity_seq  = e.seq + t.en
    from todo t
             join high h on h.yr = t.yr
             cross join ehigh e
             cross join public.legal_entity le
    where j.id = t.id
      and le.id = p_entity;
    get diagnostics n = row_count;
    return n;
end
$fn$;

alter function ledger.fn_invariant_report() rename to fn_invariant_report_r1;

create function ledger.fn_invariant_report()
    returns table
            (
                tenant_id   uuid,
                check_id    text,
                description text,
                violations  bigint
            )
    language plpgsql
    stable
    security invoker
    set search_path = ledger, public, pg_temp
as
$fn$
#variable_conflict use_column
declare
    v_tenant uuid := nullif(current_setting('app.tenant_id', true), '')::uuid;
begin
    return query select r.tenant_id, r.check_id, r.description, r.violations from ledger.fn_invariant_report_r1() r;

    -- entity_seq_gapless: per entity, max(entity_seq) - count(entity_seq), plus 1 when the minimum is not 1
    return query
        select t.id,
               'entity_seq_gapless'::text,
               'Numbered journals carry a gapless sequence per legal entity'::text,
               coalesce(c.cnt, 0)::bigint
        from public.tenant t
                 left join (select x.tenant_id, sum(x.gaps) as cnt
                            from (select j.tenant_id,
                                         max(j.entity_seq) - count(j.entity_seq)
                                             + case when min(j.entity_seq) <> 1 then 1 else 0 end as gaps
                                  from ledger.journal j
                                  where j.entity_seq is not null
                                  group by j.tenant_id, j.entity_id) x
                            group by x.tenant_id) c on c.tenant_id = t.id
        where v_tenant is null
           or t.id = v_tenant;

    -- frozen_balances_match: CLOSED periods whose period_balance differs from the sums of their postings
    return query
        select t.id,
               'frozen_balances_match'::text,
               'Frozen balances of CLOSED periods equal the sums of their postings'::text,
               coalesce(c.cnt, 0)::bigint
        from public.tenant t
                 left join (select fp.tenant_id, count(distinct fp.id) as cnt
                            from ledger.fiscal_period fp
                                     join (select coalesce(b.period_id, s.period_id)   as period_id
                                           from (select pb.period_id, pb.account_id, pb.txn_currency,
                                                        pb.debit_minor, pb.credit_minor
                                                 from ledger.period_balance pb) b
                                                    full join (select p.period_id, p.account_id, p.txn_currency,
                                                                      sum(greatest(p.functional_amount_minor, 0)) as debit_minor,
                                                                      sum(greatest(-p.functional_amount_minor, 0)) as credit_minor
                                                               from ledger.posting p
                                                                        join ledger.fiscal_period f on f.id = p.period_id
                                                               where f.status = 'CLOSED'
                                                               group by p.period_id, p.account_id, p.txn_currency) s
                                                              on s.period_id = b.period_id
                                                                  and s.account_id = b.account_id
                                                                  and s.txn_currency = b.txn_currency
                                           where b.period_id is null
                                              or s.period_id is null
                                              or b.debit_minor <> s.debit_minor
                                              or b.credit_minor <> s.credit_minor) d on d.period_id = fp.id
                            where fp.status = 'CLOSED'
                            group by fp.tenant_id) c on c.tenant_id = t.id
        where v_tenant is null
           or t.id = v_tenant;
end
$fn$;
comment on function ledger.fn_invariant_report() is
    'Ledger invariant report: R1 checks (fn_invariant_report_r1) plus entity_seq_gapless and frozen_balances_match (r2b 11.1).';
