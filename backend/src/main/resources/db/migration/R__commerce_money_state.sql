-- R__commerce_money_state: the full money-state projection of commerce.v_shipment (docs/spec/commerce.md 6.3; the
-- integrator approved this commerce-owned repeatable migration, 4.3 step 2). Flyway runs it after every versioned
-- migration, so disputes.v_exception (V7x) and settlement.v_settlement_line (V5x) exist; it runs again whenever this
-- file changes. Same columns in the same order as V31/V33; only money_state changes.
--
-- Inputs of shipment s:
--   oi      the Cash-at-courier open item SHIPMENT:{awb_normalized} of the shipment's entity (0 or 1 row);
--   banked  every REMIT item posted by a journal that cleared oi (a posting on oi's key against its side) is closed;
--   ex      the latest (trigger_date desc, id desc) exception of the shipment of type DELIVERED_NOT_REMITTED,
--           SHORT_COLLECTION, LOST_PARCEL or STATUS_CONFLICT that is not DISMISSED;
--   settled a settlement line of the shipment is MATCHED or POSTED (its return fees are booked).
-- Precedence, first match wins (6.3): CANCELLED; CREATED -> AWAITING_PICKUP; WRITTEN_OFF; RECOVERED; EXPIRED (also a
-- write-off requested after the exception expired, expired_on set); CLAIMED; LOST (status, or an open LOST_PARCEL);
-- OVERDUE (open DELIVERED_NOT_REMITTED, SHORT_COLLECTION or STATUS_CONFLICT); IN_TRANSIT; RETURNED while its item is
-- open or its fees are not settled, else CLOSED; delivered without an item and reference-only -> CLOSED; delivered
-- with no item or an open one -> the status; closed and banked -> BANKED; closed -> REMITTED.

create or replace view commerce.v_shipment with (security_invoker = true) as
select s.tenant_id,
       s.entity_id,
       s.id,
       s.order_id,
       o.order_number,
       s.awb,
       s.awb_normalized,
       s.provider_party_id,
       s.carrier_party_id,
       s.kind,
       s.status,
       case
           when s.status = 'CANCELLED' then 'CANCELLED'
           when s.status = 'CREATED' then 'AWAITING_PICKUP'
           when ex.state = 'WRITTEN_OFF' then 'WRITTEN_OFF'
           when ex.state = 'RECOVERED' then 'RECOVERED'
           when ex.state = 'EXPIRED' or (ex.state = 'WRITE_OFF_REQUESTED' and ex.expired_on is not null) then 'EXPIRED'
           when ex.state in ('IN_CLAIM', 'ACCEPTED', 'REJECTED', 'PARTIAL', 'WRITE_OFF_REQUESTED') then 'CLAIMED'
           when s.status = 'LOST' or (ex.type = 'LOST_PARCEL' and ex.state = 'OPEN') then 'LOST'
           when ex.state = 'OPEN' and ex.type in ('DELIVERED_NOT_REMITTED', 'SHORT_COLLECTION', 'STATUS_CONFLICT')
               then 'OVERDUE'
           when s.status in ('IN_TRANSIT', 'OUT_FOR_DELIVERY') then 'IN_TRANSIT'
           when s.status = 'RETURNED' and ((oi.id is not null and oi.closed_on is null) or not st.settled)
               then 'RETURNED'
           when s.status = 'RETURNED' then 'CLOSED'
           when oi.id is null and s.reference_only then 'CLOSED'
           when oi.id is null or oi.closed_on is null then s.status
           when clr.banked then 'BANKED'
           else 'REMITTED'
           end                                                  as money_state,
       coalesce((select (c.value ->> 'newMinor')::bigint
                 from jsonb_array_elements(s.cod_history) as c(value)
                 where case
                           when s.ofd_sequence is not null then (c.value ->> 'seq')::int <= s.ofd_sequence
                           when s.final_sequence is not null then (c.value ->> 'seq')::int < s.final_sequence
                           else true
                           end
                 order by (c.value ->> 'seq')::int desc
                 limit 1), s.initial_cod_minor)                 as expected_cod_minor,
       s.final_cod_minor,
       s.declared_weight_grams,
       s.zone,
       s.picked_up_on,
       s.out_for_delivery_on,
       s.delivered_on,
       s.returned_on,
       s.reference_only,
       s.currency,
       -- additions beyond SPEC 4.4
       'SHIPMENT:' || s.awb_normalized                          as open_item_key,
       o.external_id                                            as order_external_id,
       o.order_number_normalized,
       pp.code                                                  as provider_code,
       cp.code                                                  as carrier_code,
       s.initial_cod_minor,
       s.cod_due_minor,
       s.refusal_fee_minor,
       s.return_reason,
       s.related_shipment_id,
       s.related_awb,
       s.governorate,
       s.city,
       s.lost_on,
       s.last_event_at,
       s.last_event_on,
       s.last_sequence,
       s.ofd_sequence,
       s.final_sequence,
       case
           when s.reference_only then null
           when s.status = 'RETURNED' and coalesce(s.refusal_fee_minor, 0) > 0 then 'RefusalFeeCollected'
           when s.kind = 'FORWARD' and s.status = 'DELIVERED' then 'OrderDelivered'
           when s.kind = 'FORWARD' and s.status = 'PARTIALLY_DELIVERED' then 'PartialDelivery'
           when s.kind = 'EXCHANGE' and s.status = 'DELIVERED' then 'ExchangeDelivered'
           when s.kind = 'RETURN_PICKUP' and s.status = 'DELIVERED' then 'ReturnPickupRefundPaidByCourier'
           when s.kind = 'CASH_COLLECTION' and s.status = 'DELIVERED' then 'CashCollected'
           end                                                  as business_event_type,
       case
           when s.reference_only then null
           when s.status = 'RETURNED' and coalesce(s.refusal_fee_minor, 0) > 0 then 'RefusalFeeCollected:' || s.id
           when s.kind = 'FORWARD' and s.status = 'DELIVERED' then 'OrderDelivered:' || s.id
           when s.kind = 'FORWARD' and s.status = 'PARTIALLY_DELIVERED' then 'PartialDelivery:' || s.id
           when s.kind = 'EXCHANGE' and s.status = 'DELIVERED' then 'ExchangeDelivered:' || s.id
           when s.kind = 'RETURN_PICKUP' and s.status = 'DELIVERED' then 'ReturnPickupRefund:' || s.id
           when s.kind = 'CASH_COLLECTION' and s.status = 'DELIVERED' then 'CashCollected:' || s.id
           end                                                  as business_event_key,
       s.connector_id,
       s.created_at,
       s.updated_at
from commerce.shipment s
join commerce.sales_order o on o.id = s.order_id
left join party pp on pp.id = s.provider_party_id
left join party cp on cp.id = s.carrier_party_id
left join lateral (
    select i.id, i.account_id, i.item_key, i.side, i.closed_on
    from ledger.v_open_item i
    where i.entity_id = s.entity_id
      and i.account_system_key = 'CASH_AT_COURIER'
      and i.item_key = 'SHIPMENT:' || s.awb_normalized
    limit 1
    ) oi on true
left join lateral (
    -- REMIT items of the journals that cleared the item; banked when there is one and all are closed
    select count(r.id) > 0 and bool_and(r.closed_on is not null) as banked
    from ledger.v_posting p
    join ledger.v_posting rp on rp.journal_id = p.journal_id and rp.open_item_key like 'REMIT:%'
    join ledger.v_open_item r on r.entity_id = rp.entity_id and r.account_id = rp.account_id
        and r.item_key = rp.open_item_key
    where oi.closed_on is not null
      and p.entity_id = s.entity_id
      and p.account_id = oi.account_id
      and p.open_item_key = oi.item_key
      and case oi.side when 'DEBIT' then p.functional_amount_minor < 0 else p.functional_amount_minor > 0 end
    ) clr on true
left join lateral (
    select e.type, e.state, e.expired_on
    from disputes.v_exception e
    where e.shipment_id = s.id
      and e.entity_id = s.entity_id
      and e.type in ('DELIVERED_NOT_REMITTED', 'SHORT_COLLECTION', 'LOST_PARCEL', 'STATUS_CONFLICT')
      and e.state <> 'DISMISSED'
    order by e.trigger_date desc, e.id desc
    limit 1
    ) ex on true
left join lateral (
    select exists (select 1
                   from settlement.v_settlement_line l
                   where l.shipment_id = s.id
                     and l.entity_id = s.entity_id
                     and l.status in ('MATCHED', 'POSTED')) as settled
    ) st on true;

comment on column commerce.v_shipment.money_state is
    'Money-state projection (app.mizan.commerce.MoneyState, docs/spec/commerce.md 6.3) from the physical status, the ledger open item, the shipment''s exceptions and its settlement lines.';
