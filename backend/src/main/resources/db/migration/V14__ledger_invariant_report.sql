-- The ledger invariant report (SPEC 5.2, docs/spec/ledger.md 10.4): one row per (tenant, check) with the number of
-- violations. GET /api/invariants, the Proof page, SeedStoryIT and scripts/restore-drill.sh read it.
--
-- plpgsql, STABLE, SECURITY INVOKER: RLS decides what it counts. With a tenant bound (app.tenant_id, the app role) it
-- reports that tenant only; without one (the owner in the restore drill) every tenant. Checks whose source view
-- belongs to a module migrated later (commerce.v_shipment, reporting.v_waterfall_check) run through dynamic SQL
-- guarded by to_regclass, so the function compiles before them; until they exist the check reports null.

create or replace function ledger.fn_invariant_report()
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
    -- journals_balanced_functional: fewer than 2 postings, or a non-zero functional sum
    return query
        select t.id,
               'journals_balanced_functional'::text,
               'Every journal has at least two postings and sums to zero in the functional currency'::text,
               coalesce(c.cnt, 0)::bigint
        from public.tenant t
                 left join (select j.tenant_id, count(*) as cnt
                            from ledger.journal j
                                     left join (select p.journal_id,
                                                       count(*)                       as lines,
                                                       sum(p.functional_amount_minor) as total
                                                from ledger.posting p
                                                group by p.journal_id) s on s.journal_id = j.id
                            where coalesce(s.lines, 0) < 2
                               or s.total <> 0
                            group by j.tenant_id) c on c.tenant_id = t.id
        where v_tenant is null
           or t.id = v_tenant;

    -- journals_balanced_per_currency: a non-zero transaction sum in some currency
    return query
        select t.id,
               'journals_balanced_per_currency'::text,
               'Every journal sums to zero in each transaction currency'::text,
               coalesce(c.cnt, 0)::bigint
        from public.tenant t
                 left join (select x.tenant_id, count(distinct x.journal_id) as cnt
                            from (select p.tenant_id, p.journal_id
                                  from ledger.posting p
                                  group by p.tenant_id, p.journal_id, p.txn_currency
                                  having sum(p.txn_amount_minor) <> 0) x
                            group by x.tenant_id) c on c.tenant_id = t.id
        where v_tenant is null
           or t.id = v_tenant;

    -- open_items_match_postings: every open item equals the sum of its postings (and every keyed posting has its item)
    return query
        select t.id,
               'open_items_match_postings'::text,
               'Every open item''s balance, functional balance and posting count equal its postings'::text,
               coalesce(c.cnt, 0)::bigint
        from public.tenant t
                 left join (select coalesce(o.tenant_id, s.tenant_id) as tenant_id, count(*) as cnt
                            from ledger.open_item o
                                     full join (select p.tenant_id,
                                                       p.entity_id,
                                                       p.account_id,
                                                       p.open_item_key,
                                                       sum(p.txn_amount_minor)        as balance,
                                                       sum(p.functional_amount_minor) as functional_balance,
                                                       count(*)                       as postings
                                                from ledger.posting p
                                                where p.open_item_key is not null
                                                group by p.tenant_id, p.entity_id, p.account_id,
                                                         p.open_item_key) s
                                               on s.entity_id = o.entity_id
                                                   and s.account_id = o.account_id
                                                   and s.open_item_key = o.item_key
                            where o.id is null
                               or s.open_item_key is null
                               or o.balance_minor <> s.balance
                               or o.functional_balance_minor <> s.functional_balance
                               or o.posting_count <> s.postings
                            group by coalesce(o.tenant_id, s.tenant_id)) c on c.tenant_id = t.id
        where v_tenant is null
           or t.id = v_tenant;

    -- open_items_not_crossed: balance and original on the item's side, |balance| <= |original|
    return query
        select t.id,
               'open_items_not_crossed'::text,
               'No open item crossed zero: balance and original stay on the item''s side'::text,
               coalesce(c.cnt, 0)::bigint
        from public.tenant t
                 left join (select o.tenant_id, count(*) as cnt
                            from ledger.open_item o
                            where (o.side = 'DEBIT' and (o.balance_minor < 0 or o.original_minor < 0))
                               or (o.side = 'CREDIT' and (o.balance_minor > 0 or o.original_minor > 0))
                               or abs(o.balance_minor) > abs(o.original_minor)
                            group by o.tenant_id) c on c.tenant_id = t.id
        where v_tenant is null
           or t.id = v_tenant;

    -- no_posting_after_close: nothing was booked into a CLOSED period after it closed
    return query
        select t.id,
               'no_posting_after_close'::text,
               'No posting was written into a closed period after it closed'::text,
               coalesce(c.cnt, 0)::bigint
        from public.tenant t
                 left join (select p.tenant_id, count(*) as cnt
                            from ledger.posting p
                                     join ledger.fiscal_period fp on fp.id = p.period_id
                            where fp.status = 'CLOSED'
                              and p.created_at > fp.closed_at
                            group by p.tenant_id) c on c.tenant_id = t.id
        where v_tenant is null
           or t.id = v_tenant;

    -- one_live_journal_per_event: at most one unreversed journal per event; generation n + 1 only after n is reversed
    return query
        select t.id,
               'one_live_journal_per_event'::text,
               'Every business event has at most one live journal, and each generation follows a reversed one'::text,
               coalesce(c.cnt, 0)::bigint
        from public.tenant t
                 left join (select v.tenant_id, count(distinct v.business_event_id) as cnt
                            from (select j.tenant_id, j.business_event_id
                                  from ledger.journal j
                                  where j.business_event_id is not null
                                    and not exists (select 1 from ledger.journal r where r.reverses_journal_id = j.id)
                                  group by j.tenant_id, j.business_event_id
                                  having count(*) > 1
                                  union all
                                  select j.tenant_id, j.business_event_id
                                  from ledger.journal j
                                  where j.generation > 1
                                    and not exists (select 1
                                                    from ledger.journal prev
                                                             join ledger.journal rev on rev.reverses_journal_id = prev.id
                                                    where prev.business_event_id = j.business_event_id
                                                      and prev.generation = j.generation - 1)) v
                            group by v.tenant_id) c on c.tenant_id = t.id
        where v_tenant is null
           or t.id = v_tenant;

    -- reversals_mirror_live_journals: a reversal targets a non-reversal and negates exactly its lines
    return query
        select t.id,
               'reversals_mirror_live_journals'::text,
               'Every reversal negates exactly the lines of a journal that is not itself a reversal'::text,
               coalesce(c.cnt, 0)::bigint
        from public.tenant t
                 left join (select r.tenant_id, count(*) as cnt
                            from ledger.journal r
                                     join ledger.journal tj on tj.id = r.reverses_journal_id
                            where r.kind = 'REVERSAL'
                              and (tj.kind = 'REVERSAL'
                                or exists ((select p.account_id, p.txn_currency, -p.txn_amount_minor,
                                                   -p.functional_amount_minor, p.open_item_key
                                            from ledger.posting p
                                            where p.journal_id = tj.id
                                            except all
                                            select q.account_id, q.txn_currency, q.txn_amount_minor,
                                                   q.functional_amount_minor, q.open_item_key
                                            from ledger.posting q
                                            where q.journal_id = r.id)
                                           union all
                                           (select q.account_id, q.txn_currency, q.txn_amount_minor,
                                                   q.functional_amount_minor, q.open_item_key
                                            from ledger.posting q
                                            where q.journal_id = r.id
                                            except all
                                            select p.account_id, p.txn_currency, -p.txn_amount_minor,
                                                   -p.functional_amount_minor, p.open_item_key
                                            from ledger.posting p
                                            where p.journal_id = tj.id)))
                            group by r.tenant_id) c on c.tenant_id = t.id
        where v_tenant is null
           or t.id = v_tenant;

    -- numbering_gapless: per (entity, year) the numbers are 1..count
    return query
        select t.id,
               'numbering_gapless'::text,
               'Journal numbers are gapless per entity and year'::text,
               coalesce(c.cnt, 0)::bigint
        from public.tenant t
                 left join (select y.tenant_id,
                                   sum((y.max_seq - y.numbered) + case when y.min_seq <> 1 then 1 else 0 end) as cnt
                            from (select j.tenant_id,
                                         j.entity_id,
                                         j.number_year,
                                         max(j.number_seq) as max_seq,
                                         min(j.number_seq) as min_seq,
                                         count(*)          as numbered
                                  from ledger.journal j
                                  where j.number is not null
                                  group by j.tenant_id, j.entity_id, j.number_year) y
                            group by y.tenant_id) c on c.tenant_id = t.id
        where v_tenant is null
           or t.id = v_tenant;

    -- cash_at_courier_keys_known: every open cash-at-courier item is a known shipment or an opening item
    if to_regclass('commerce.v_shipment') is null then
        return query
            select t.id,
                   'cash_at_courier_keys_known'::text,
                   'Every open cash-at-courier item is a shipment of the entity or an opening item'::text,
                   null::bigint
            from public.tenant t
            where v_tenant is null
               or t.id = v_tenant;
    else
        return query execute $q$
            select t.id,
                   'cash_at_courier_keys_known'::text,
                   'Every open cash-at-courier item is a shipment of the entity or an opening item'::text,
                   coalesce(c.cnt, 0)::bigint
            from public.tenant t
                     left join (select o.tenant_id, count(*) as cnt
                                from ledger.open_item o
                                         join ledger.account a on a.id = o.account_id
                                where a.system_key = 'CASH_AT_COURIER'
                                  and o.closed_on is null
                                  and o.key_prefix = 'SHIPMENT'
                                  and not exists (select 1
                                                  from commerce.v_shipment s
                                                  where s.entity_id = o.entity_id
                                                    and s.awb_normalized = substr(o.item_key, 10))
                                  and not exists (select 1
                                                  from ledger.posting p
                                                           join ledger.fiscal_period fp on fp.id = p.period_id
                                                  where fp.kind = 'OPENING'
                                                    and p.entity_id = o.entity_id
                                                    and p.account_id = o.account_id
                                                    and p.open_item_key = o.item_key)
                                group by o.tenant_id) c on c.tenant_id = t.id
            where $1 is null
               or t.id = $1
            $q$ using v_tenant;
    end if;

    -- waterfall_bands_sum: the waterfall's bands add up (reporting)
    if to_regclass('reporting.v_waterfall_check') is null then
        return query
            select t.id,
                   'waterfall_bands_sum'::text,
                   'The COD waterfall bands add up to the expected COD'::text,
                   null::bigint
            from public.tenant t
            where v_tenant is null
               or t.id = v_tenant;
    else
        return query execute $q$
            select t.id,
                   'waterfall_bands_sum'::text,
                   'The COD waterfall bands add up to the expected COD'::text,
                   coalesce(c.cnt, 0)::bigint
            from public.tenant t
                     left join (select w.tenant_id, count(*) as cnt
                                from reporting.v_waterfall_check w
                                where w.difference_minor <> 0
                                group by w.tenant_id) c on c.tenant_id = t.id
            where $1 is null
               or t.id = $1
            $q$ using v_tenant;
    end if;
end
$fn$;

comment on function ledger.fn_invariant_report() is
    'Ledger invariant report: one row per (visible tenant, check) with the violation count; null when the check''s source view does not exist yet (docs/spec/ledger.md 10.4).';
