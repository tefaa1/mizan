-- V89_3: provider reports of R2a (docs/spec/r2a.md 3): scorecard, leakage, courier balance tie-out.
-- Bodies by the REP lane; the column lists are the contract of phase C. Read other modules' views only.

-- Scorecard per provider and month (yyyy-mm of delivery, of the return for returned parcels, else of the pickup).
create view reporting.v_courier_scorecard with (security_invoker = true) as
with ship as (select s.tenant_id,
                     s.entity_id,
                     s.id,
                     s.provider_party_id,
                     s.currency,
                     s.delivered_on,
                     s.returned_on,
                     s.status,
                     to_char(coalesce(s.delivered_on, s.returned_on, s.picked_up_on), 'YYYY-MM') as period
              from commerce.v_shipment s
              where s.kind = 'FORWARD'
                and s.provider_party_id is not null
                and s.picked_up_on is not null
                and not s.reference_only),
     lines as (select l.shipment_id,
                      sum(l.charged_fees_minor)::bigint                                     as fees_minor,
                      count(*)::bigint                                                      as audited,
                      count(*) filter (where l.charged_fees_minor > l.expected_fees_minor)::bigint as overcharged,
                      min(l.remit_lag_bd)                                                   as lag_bd
               from settlement.v_settlement_line l
               where l.line_role = 'PARCEL'
                 and l.status = 'POSTED'
                 and l.shipment_id is not null
               group by l.shipment_id),
     exc as (select x.shipment_id,
                    sum(x.claimable_minor)::bigint as claimable_minor,
                    sum(x.recovered_minor)::bigint as recovered_minor
             from disputes.v_exception x
             where x.shipment_id is not null
               and x.state <> 'DISMISSED'
             group by x.shipment_id)
select sh.tenant_id,
       sh.entity_id,
       sh.provider_party_id,
       min(pt.code)                                                                       as provider_code,
       sh.period,
       count(*)::bigint                                                                   as parcels_shipped,
       count(*) filter (where sh.delivered_on is not null)::bigint                        as parcels_delivered,
       count(*) filter (where sh.returned_on is not null and sh.delivered_on is null)::bigint as parcels_returned,
       count(*) filter (where sh.returned_on is not null and sh.delivered_on is null)::bigint as rto_k,
       count(*) filter (where sh.delivered_on is not null or sh.returned_on is not null)::bigint as rto_n,
       coalesce(sum(l.fees_minor), 0)::bigint                                             as fees_minor,
       (coalesce(sum(l.fees_minor), 0)
           / greatest(count(*) filter (where sh.delivered_on is not null or sh.returned_on is not null), 1))::bigint
                                                                                          as fee_per_parcel_minor,
       coalesce(sum(l.audited), 0)::bigint                                                as lines_audited,
       coalesce(sum(l.overcharged), 0)::bigint                                            as lines_overcharged,
       (percentile_disc(0.5) within group (order by l.lag_bd)
           filter (where l.lag_bd is not null and sh.delivered_on is not null))::int     as lag_p50_bd,
       (percentile_disc(0.9) within group (order by l.lag_bd)
           filter (where l.lag_bd is not null and sh.delivered_on is not null))::int     as lag_p90_bd,
       count(l.lag_bd) filter (where sh.delivered_on is not null)::bigint                 as lag_sample_size,
       coalesce(sum(x.claimable_minor), 0)::bigint                                        as claimable_minor,
       coalesce(sum(x.recovered_minor), 0)::bigint                                        as recovered_minor,
       sh.currency
from ship sh
         join party pt on pt.id = sh.provider_party_id
         left join lines l on l.shipment_id = sh.id
         left join exc x on x.shipment_id = sh.id
group by sh.tenant_id, sh.entity_id, sh.provider_party_id, sh.period, sh.currency;

-- Leakage per provider and month of the trigger date (dismissed exceptions are not leakage).
create view reporting.v_leakage with (security_invoker = true) as
select e.tenant_id,
       e.entity_id,
       e.provider_party_id,
       min(pt.code)                                                                as provider_code,
       to_char(e.trigger_date, 'YYYY-MM')                                          as period,
       count(*)::bigint                                                            as exception_count,
       coalesce(sum(e.exposure_minor), 0)::bigint                                  as exposure_minor,
       coalesce(sum(e.claimable_minor), 0)::bigint                                 as claimable_minor,
       coalesce(sum(e.claimable_minor) filter (where e.claim_id is not null), 0)::bigint as claimed_minor,
       coalesce(sum(e.claimable_minor - e.recovered_minor) filter (where e.state = 'EXPIRED'), 0)::bigint
                                                                                   as expired_minor,
       coalesce(sum(e.recovered_minor), 0)::bigint                                 as recovered_minor,
       coalesce(sum(e.written_off_minor), 0)::bigint                               as written_off_minor,
       e.currency
from disputes.v_exception e
         join party pt on pt.id = e.provider_party_id
where e.state <> 'DISMISSED'
group by e.tenant_id, e.entity_id, e.provider_party_id, to_char(e.trigger_date, 'YYYY-MM'), e.currency;

-- Cash-at-courier book balance per AWB of a provider from postings dated on or before as_of (helper of the tie-out).
create function reporting.fn_courier_book_by_awb(p_entity uuid, p_provider uuid, p_as_of date)
    returns table
            (
                awb_normalized text,
                awb            text,
                shipment_id    uuid,
                order_number   text,
                book_minor     bigint
            )
    language sql
    stable
    security invoker
as
$fn$
select s.awb_normalized, min(s.awb), (array_agg(s.id))[1], min(s.order_number),
       sum(p.functional_amount_minor)::bigint
from ledger.v_posting p
         join commerce.v_shipment s on s.entity_id = p.entity_id and s.open_item_key = p.open_item_key
where p.entity_id = p_entity
  and p.account_system_key = 'CASH_AT_COURIER'
  and p.document_date <= p_as_of
  and s.provider_party_id = p_provider
group by s.awb_normalized
having sum(p.functional_amount_minor) <> 0
$fn$;

-- AWB differences of one BALANCE_REPORT against the books.
create function reporting.fn_courier_balance_tieout_lines(p_statement uuid)
    returns table
            (
                awb              text,
                shipment_id      uuid,
                order_number     text,
                reported_minor   bigint,
                book_minor       bigint,
                difference_minor bigint,
                reason           text
            )
    language sql
    stable
    security invoker
as
$fn$
with st as (select s.id, s.entity_id, s.counterparty_party_id, s.period_end
            from intake.v_statement s
            where s.id = p_statement
              and s.kind = 'BALANCE_REPORT'),
     rep as (select l.awb_normalized, min(l.awb) as awb, sum(l.amount_minor)::bigint as reported_minor
             from intake.v_statement_line l
             where l.statement_id = p_statement
               and l.awb_normalized is not null
             group by l.awb_normalized),
     book as (select b.*
              from st
                       cross join lateral reporting.fn_courier_book_by_awb(st.entity_id, st.counterparty_party_id,
                                                                           st.period_end) b)
select coalesce(book.awb, rep.awb),
       coalesce(book.shipment_id, sh.id),
       coalesce(book.order_number, sh.order_number),
       coalesce(rep.reported_minor, 0)::bigint,
       coalesce(book.book_minor, 0)::bigint,
       (coalesce(rep.reported_minor, 0) - coalesce(book.book_minor, 0))::bigint,
       case
           when rep.awb_normalized is null then 'MISSING_IN_REPORT'
           when book.awb_normalized is null then 'MISSING_IN_BOOKS'
           else 'AMOUNT' end
from rep
         full join book on book.awb_normalized = rep.awb_normalized
         left join lateral (select s.id, s.order_number
                            from commerce.v_shipment s, st
                            where s.entity_id = st.entity_id
                              and s.awb_normalized = rep.awb_normalized
                            order by s.created_at desc
                            limit 1) sh on book.awb_normalized is null
where coalesce(rep.reported_minor, 0) <> coalesce(book.book_minor, 0)
order by 7, 1
$fn$;

create view reporting.v_courier_balance_tieout with (security_invoker = true) as
select s.tenant_id,
       s.entity_id,
       s.id                                                        as statement_id,
       s.counterparty_party_id                                     as provider_party_id,
       pt.code                                                     as provider_code,
       s.period_end                                                as as_of_date,
       rep.reported_minor,
       book.book_minor,
       (rep.reported_minor - book.book_minor)::bigint              as difference_minor,
       coalesce(ct.tolerance_minor, 0)::bigint                     as tolerance_minor,
       abs(rep.reported_minor - book.book_minor) > coalesce(ct.tolerance_minor, 0) as flagged,
       diff.awb_differences
from intake.v_statement s
         join party pt on pt.id = s.counterparty_party_id
         cross join lateral (select coalesce(sum(l.amount_minor), 0)::bigint as reported_minor
                             from intake.v_statement_line l
                             where l.statement_id = s.id) rep
         cross join lateral (select coalesce(sum(b.book_minor), 0)::bigint as book_minor
                             from reporting.fn_courier_book_by_awb(s.entity_id, s.counterparty_party_id,
                                                                   s.period_end) b) book
         cross join lateral (select count(*)::bigint as awb_differences
                             from reporting.fn_courier_balance_tieout_lines(s.id)) diff
         left join lateral (select t.tolerance_minor
                            from settlement.v_contract_terms t
                            where t.entity_id = s.entity_id
                              and t.provider_party_id = s.counterparty_party_id
                              and t.effective_from <= s.period_end
                              and (t.effective_to is null or t.effective_to >= s.period_end)
                            order by t.effective_from desc
                            limit 1) ct on true
where s.kind = 'BALANCE_REPORT';

grant select on reporting.v_courier_scorecard, reporting.v_leakage, reporting.v_courier_balance_tieout to mizan_app;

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
