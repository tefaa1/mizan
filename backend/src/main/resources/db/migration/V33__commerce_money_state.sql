-- V33: the money-state projection of commerce.v_shipment from the ledger (docs/spec/commerce.md 4.3 step 1, 6.3).
-- Same columns in the same order as V31; only money_state changes. The ledger views exist by now (V11); the
-- exception-driven states (OVERDUE, CLAIMED, RECOVERED, WRITTEN_OFF, EXPIRED, LOST via LOST_PARCEL) and the
-- RETURNED -> CLOSED rule read disputes.v_exception and settlement.v_settlement_line, which later migrations create:
-- R__commerce_money_state.sql replaces this view with the full expression after every versioned migration.
--
-- Ledger inputs of shipment s:
--   oi     the Cash-at-courier open item SHIPMENT:{awb_normalized} of the shipment's entity (0 or 1 row);
--   banked every REMIT item posted by a journal that cleared oi (a posting on oi's key against its side) is closed.
-- Precedence here (6.3 rows 1, 2, 7, 9-15 without the disputes and settlement inputs):
--   CANCELLED; CREATED -> AWAITING_PICKUP; LOST; IN_TRANSIT / OUT_FOR_DELIVERY -> IN_TRANSIT; RETURNED;
--   delivered without an item and reference-only -> CLOSED; delivered with no item or an open one -> the status;
--   closed item and banked -> BANKED; closed item -> REMITTED.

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
           when s.status = 'LOST' then 'LOST'
           when s.status in ('IN_TRANSIT', 'OUT_FOR_DELIVERY') then 'IN_TRANSIT'
           when s.status = 'RETURNED' then 'RETURNED'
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
    ) clr on true;

comment on column commerce.v_shipment.money_state is
    'Money-state projection (app.mizan.commerce.MoneyState, docs/spec/commerce.md 6.3) from the physical status and the ledger open item; R__commerce_money_state.sql adds the disputes and settlement inputs.';
