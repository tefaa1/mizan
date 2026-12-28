-- V39_5_1: body of the R2b contract function commerce.fn_goods_in_transit (docs/spec/r2b.md 3.5; signature frozen by
-- V39_5). Units out of the warehouse but neither sold nor back on its shelf at as_of, valued at the unit cost in force
-- on as_of (v_product_cost via fn_sku_costs_at):
--   IN_TRANSIT         FORWARD and EXCHANGE outbound lines picked up on or before as_of, not delivered, returned or
--                      lost by then;
--   PARTIAL_REFUSED    the refused units of a partial delivery (delivered by as_of) not yet back by as_of;
--   RETURN_IN_TRANSIT  RETURN_PICKUP lines collected (picked up) by as_of and not yet received (delivered back) by then,
--                      and the BACK lines of an exchange delivered by as_of whose returned item is not back yet.
create or replace function commerce.fn_goods_in_transit(entity uuid, as_of date)
    returns table
            (
                shipment_id     uuid,
                awb             text,
                sku             text,
                qty             int,
                unit_cost_minor bigint,
                value_minor     bigint,
                reason          text
            )
    language sql
    stable
    security invoker
    set search_path = commerce, public, pg_temp
as
$fn$
with units as (
    select s.id as shipment_id, s.awb, l.sku, l.qty, 'IN_TRANSIT'::text as reason
    from commerce.shipment s
             join commerce.shipment_line l on l.shipment_id = s.id and l.direction = 'OUT'
    where s.entity_id = entity
      and not s.reference_only
      and s.kind in ('FORWARD', 'EXCHANGE')
      and s.picked_up_on <= as_of
      and s.status <> 'CANCELLED'
      and (s.delivered_on is null or s.delivered_on > as_of)
      and (s.returned_on is null or s.returned_on > as_of)
      and (s.lost_on is null or s.lost_on > as_of)
    union all
    select s.id, s.awb, l.sku, l.qty - coalesce(l.delivered_qty, 0), 'PARTIAL_REFUSED'
    from commerce.shipment s
             join commerce.shipment_line l on l.shipment_id = s.id and l.direction = 'OUT'
    where s.entity_id = entity
      and not s.reference_only
      and s.status = 'PARTIALLY_DELIVERED'
      and s.delivered_on <= as_of
      and (s.returned_on is null or s.returned_on > as_of)
      and l.qty > coalesce(l.delivered_qty, 0)
    union all
    select s.id, s.awb, l.sku, l.qty, 'RETURN_IN_TRANSIT'
    from commerce.shipment s
             join commerce.shipment_line l on l.shipment_id = s.id
    where s.entity_id = entity
      and not s.reference_only
      and s.kind = 'RETURN_PICKUP'
      and s.picked_up_on <= as_of
      and s.status <> 'CANCELLED'
      and (s.delivered_on is null or s.delivered_on > as_of)
      and (s.lost_on is null or s.lost_on > as_of)
    union all
    select s.id, s.awb, l.sku, l.qty, 'RETURN_IN_TRANSIT'
    from commerce.shipment s
             join commerce.shipment_line l on l.shipment_id = s.id and l.direction = 'BACK'
    where s.entity_id = entity
      and not s.reference_only
      and s.kind = 'EXCHANGE'
      and s.delivered_on <= as_of
      and (s.returned_on is null or s.returned_on > as_of)
)
select u.shipment_id, u.awb, u.sku, u.qty, coalesce(c.unit_cost_minor, 0),
       coalesce(c.unit_cost_minor, 0) * u.qty, u.reason
from units u
         left join commerce.fn_sku_costs_at(entity, as_of) c on c.sku = u.sku
where u.qty > 0
order by u.reason, u.awb, u.sku
$fn$;
