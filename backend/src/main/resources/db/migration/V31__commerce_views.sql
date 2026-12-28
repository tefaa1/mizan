-- The commerce SQL contract (SPEC 4.4): other modules read these views, never the base tables. Every view is
-- security_invoker, so the caller's tenant and entity policies apply (lanes rule 10). After tenant_id and entity_id the
-- SPEC columns come first, in SPEC order; columns may be appended within a release, never renamed or dropped.
-- Design: docs/spec/commerce.md section 4.

-- Orders ---------------------------------------------------------------------------------------------------------------
create view commerce.v_order with (security_invoker = true) as
select o.tenant_id,
       o.entity_id,
       o.id,
       o.order_number,
       o.external_id,
       o.channel,
       o.ordered_at,
       o.payment_method,
       o.currency,
       o.total_minor,
       o.status,
       o.reference_only,
       -- additions beyond SPEC 4.4
       o.order_number_normalized,
       o.ordered_on,
       o.source,
       o.connector_id,
       o.subtotal_minor,
       o.discount_minor,
       o.shipping_gross_minor,
       o.shipping_vat_minor,
       o.tax_minor,
       o.customer_label,
       o.ship_governorate as governorate,
       o.ship_city        as city,
       o.cancelled_at,
       o.cancel_reason,
       o.created_at,
       o.updated_at
from commerce.sales_order o;

comment on view commerce.v_order is
    'Orders (SPEC 4.4). Personal data (encrypted name and phone, blind indexes) is deliberately not exposed.';
comment on column commerce.v_order.order_number is 'Store order number without #, e.g. SB7510.';
comment on column commerce.v_order.external_id is 'The store''s order id.';
comment on column commerce.v_order.channel is 'Sales channel code (SHOPIFY in R1).';
comment on column commerce.v_order.payment_method is 'COD or PREPAID.';
comment on column commerce.v_order.total_minor is 'Order total, VAT and shipping included, minor units.';
comment on column commerce.v_order.status is 'OPEN, SHIPPED, DELIVERED, PARTIALLY_DELIVERED, RETURNED, LOST or CANCELLED.';
comment on column commerce.v_order.reference_only is 'Ordered before the entity''s cut-over date: never posts.';
comment on column commerce.v_order.order_number_normalized is 'Matching key of the order number (commerce.fn_normalize_awb).';
comment on column commerce.v_order.ordered_on is 'Order date in the entity time zone.';

create view commerce.v_order_line with (security_invoker = true) as
select l.tenant_id,
       l.entity_id,
       l.id,
       l.order_id,
       l.line_no,
       l.external_id,
       l.product_id,
       l.sku,
       l.title,
       l.qty,
       l.unit_price_minor,
       l.discount_minor,
       l.gross_minor,
       l.net_minor,
       l.vat_minor,
       l.tax_code,
       l.vat_rate_bp,
       o.currency,
       coalesce(q.shipped_qty, 0)   as shipped_qty,
       coalesce(q.delivered_qty, 0) as delivered_qty,
       coalesce(q.returned_qty, 0)  as returned_qty
from commerce.sales_order_line l
join commerce.sales_order o on o.id = l.order_id
left join lateral (
    select sum(sl.qty) filter (where sl.direction = 'OUT' and s.kind = 'FORWARD'
                                   and s.status <> 'CANCELLED')                     as shipped_qty,
           sum(sl.delivered_qty) filter (where sl.direction = 'OUT')                as delivered_qty,
           sum(sl.delivered_qty) filter (where sl.direction = 'BACK')               as returned_qty
    from commerce.shipment_line sl
    join commerce.shipment s on s.id = sl.shipment_id
    where sl.order_line_id = l.id
    ) q on true;

comment on view commerce.v_order_line is
    'Order lines with shipped, delivered and returned quantities summed over the order''s shipments.';
comment on column commerce.v_order_line.shipped_qty is 'Quantity on non-cancelled FORWARD shipments.';
comment on column commerce.v_order_line.delivered_qty is 'Quantity delivered to the customer (OUT lines at their final event).';
comment on column commerce.v_order_line.returned_qty is 'Quantity collected back from the customer (exchanges and return pickups).';

-- Shipments ------------------------------------------------------------------------------------------------------------
-- money_state: CONTRACT PLACEHOLDER. The final projection (docs/spec/commerce.md 6.3) reads ledger.v_open_item,
-- ledger.v_posting and disputes.v_exception, which do not exist when this migration runs; until the build phase
-- replaces this view (same columns, same order) the state is derived from the physical status alone.
-- expected_cod_minor: the last COD value at or before out-for-delivery (SPEC 5.3), from cod_history.
create view commerce.v_shipment with (security_invoker = true) as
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
       case s.status
           when 'CREATED' then 'AWAITING_PICKUP'
           when 'OUT_FOR_DELIVERY' then 'IN_TRANSIT'
           else s.status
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
left join party cp on cp.id = s.carrier_party_id;

comment on view commerce.v_shipment is
    'Shipments (SPEC 4.4) with the money-state projection and the expected COD. One row per AWB.';
comment on column commerce.v_shipment.awb_normalized is 'Matching key of the AWB (commerce.fn_normalize_awb).';
comment on column commerce.v_shipment.provider_party_id is 'Party that settles the COD (courier or aggregator).';
comment on column commerce.v_shipment.carrier_party_id is 'Party that carries the parcel (differs from the provider under an aggregator).';
comment on column commerce.v_shipment.kind is 'FORWARD, EXCHANGE, RETURN_PICKUP or CASH_COLLECTION.';
comment on column commerce.v_shipment.status is 'Physical status from the courier feed.';
comment on column commerce.v_shipment.money_state is
    'Money-state projection (app.mizan.commerce.MoneyState). Contract placeholder from the status only until the build phase adds the ledger and disputes inputs.';
comment on column commerce.v_shipment.expected_cod_minor is
    'Last COD value at or before out-for-delivery (initial COD when none changed); what settlement expects.';
comment on column commerce.v_shipment.final_cod_minor is 'COD the courier reported as collected at the final event.';
comment on column commerce.v_shipment.reference_only is 'Order dated before cut-over: never posts; its AWB resolves to a go-live open item.';
comment on column commerce.v_shipment.open_item_key is 'Ledger open-item key of the shipment''s Cash-at-courier item.';
comment on column commerce.v_shipment.cod_due_minor is 'What the courier owes for the shipment per commerce (set at the final event).';
comment on column commerce.v_shipment.business_event_type is 'Business event commerce submits for the shipment''s final state (null: none).';
comment on column commerce.v_shipment.business_event_key is 'Key of that event in ledger.v_business_event.';

create view commerce.v_shipment_line with (security_invoker = true) as
select sl.tenant_id,
       sl.entity_id,
       sl.shipment_id,
       sl.order_line_id,
       sl.sku,
       sl.qty,
       sl.delivered_qty,
       sl.gross_minor,
       sl.unit_cost_minor,
       -- additions beyond SPEC 4.4
       sl.id,
       sl.line_no,
       sl.direction,
       sl.product_id,
       sl.concession_minor,
       sl.delivered_gross_minor,
       sl.delivered_net_minor,
       sl.delivered_vat_minor,
       sl.tax_code,
       sl.vat_rate_bp,
       sl.cost_minor,
       s.currency
from commerce.shipment_line sl
join commerce.shipment s on s.id = sl.shipment_id;

comment on view commerce.v_shipment_line is 'Shipment lines with delivered quantities (SPEC 4.4).';
comment on column commerce.v_shipment_line.delivered_qty is 'Delivered (OUT) or collected (BACK) quantity; null before the final event.';
comment on column commerce.v_shipment_line.gross_minor is 'VAT-inclusive value of qty before any COD concession.';
comment on column commerce.v_shipment_line.unit_cost_minor is 'Standard unit cost frozen at the final event.';
comment on column commerce.v_shipment_line.direction is 'OUT = to the customer, BACK = from the customer.';
comment on column commerce.v_shipment_line.delivered_gross_minor is 'Value of delivered_qty after the concession: the amount that posts.';

create view commerce.v_cod_change with (security_invoker = true) as
select s.tenant_id,
       s.entity_id,
       s.id                                       as shipment_id,
       (c.value ->> 'seq')::int                   as seq,
       c.value ->> 'source'                       as source,
       (c.value ->> 'oldMinor')::bigint           as old_minor,
       (c.value ->> 'newMinor')::bigint           as new_minor,
       (c.value ->> 'changedAt')::timestamptz     as changed_at,
       case
           when s.ofd_sequence is not null then (c.value ->> 'seq')::int <= s.ofd_sequence
           when s.final_sequence is not null then (c.value ->> 'seq')::int < s.final_sequence
           else true
           end                                    as before_out_for_delivery,
       -- additions beyond SPEC 4.4
       s.awb,
       s.awb_normalized,
       s.currency,
       c.value ->> 'reason'                       as reason,
       c.value ->> 'providerEventId'              as provider_event_id
from commerce.shipment s
cross join lateral jsonb_array_elements(s.cod_history) as c(value);

comment on view commerce.v_cod_change is 'COD changes of shipments, one row per entry of shipment.cod_history (SPEC 4.4).';
comment on column commerce.v_cod_change.seq is 'Courier sequence of the change (shared with the status events of the shipment).';
comment on column commerce.v_cod_change.source is 'COURIER_DASHBOARD (courier feed), STATUS_EVENT (inferred from a status event''s COD) or the feed''s own source.';
comment on column commerce.v_cod_change.before_out_for_delivery is
    'True when the change is at or before the out-for-delivery event (provisionally true while the parcel has not gone out); only these explain a lower collection.';

-- Catalog --------------------------------------------------------------------------------------------------------------
create view commerce.v_product with (security_invoker = true) as
select p.tenant_id,
       p.id,
       p.sku,
       p.name_en,
       p.name_ar,
       p.category,
       p.grams,
       p.tax_code,
       p.list_price_minor,
       p.currency,
       p.active,
       p.source,
       p.created_at,
       p.updated_at
from commerce.product p;

comment on view commerce.v_product is 'Tenant-wide product catalog (tenant RLS only).';

create view commerce.v_product_cost with (security_invoker = true) as
select c.tenant_id,
       c.entity_id,
       c.id,
       c.product_id,
       p.sku,
       c.effective_from,
       lead(c.effective_from) over (partition by c.entity_id, c.product_id order by c.effective_from) - 1
                         as effective_to,
       c.revision,
       c.unit_cost_minor,
       c.currency,
       c.source,
       c.source_ref,
       c.created_at
from (select distinct on (pc.entity_id, pc.product_id, pc.effective_from) pc.*
      from commerce.product_cost pc
      order by pc.entity_id, pc.product_id, pc.effective_from, pc.revision desc) c
join commerce.product p on p.id = c.product_id;

comment on view commerce.v_product_cost is
    'Effective unit costs per entity and SKU: the latest revision of each effective date, effective_to inclusive (null = open).';
comment on column commerce.v_product_cost.effective_to is 'Last day the cost applies (the day before the next effective_from), null while current.';

-- Views are read-only for the application (the schema default privileges also granted INSERT and UPDATE).
revoke insert, update on commerce.v_order, commerce.v_order_line, commerce.v_shipment, commerce.v_shipment_line,
    commerce.v_cod_change, commerce.v_product, commerce.v_product_cost from mizan_app;
