-- V19_7: ledger addition of R2c (docs/spec/r2c.md 2.2): fn_open_items_as_of only. R1 already publishes v_fx_rate,
-- v_business_event (with payload) and business_event_source_idx (r2c D39).

-- Every open-item key whose postings with document_date <= p_as_of sum to a non-zero transaction amount (a reversal
-- counts on its own document date). Treasury's backtests rebuild the open items of a past Sunday with it.
create function ledger.fn_open_items_as_of(p_entity uuid, p_as_of date)
    returns table
            (
                account_id         uuid,
                account_system_key text,
                item_key           text,
                key_prefix         text,
                party_id           uuid,
                currency           char(3),
                balance_minor      bigint,
                opened_on          date,
                last_movement_on   date
            )
    language sql
    stable
    security invoker
    set search_path = pg_catalog, public
as
$fn$
select p.account_id,
       a.system_key,
       p.open_item_key,
       split_part(p.open_item_key, ':', 1),
       (array_agg(p.party_id order by p.document_date, p.id) filter (where p.party_id is not null))[1],
       min(p.txn_currency)::char(3),
       sum(p.txn_amount_minor)::bigint,
       min(p.document_date),
       max(p.document_date)
from ledger.posting p
         join ledger.account a on a.id = p.account_id
where p.entity_id = p_entity
  and p.open_item_key is not null
  and p.document_date <= p_as_of
group by p.account_id, a.system_key, p.open_item_key
having sum(p.txn_amount_minor) <> 0
$fn$;
comment on function ledger.fn_open_items_as_of(uuid, date) is
    'R2c: open items of an entity as they stood on a past date (treasury backtests).';
