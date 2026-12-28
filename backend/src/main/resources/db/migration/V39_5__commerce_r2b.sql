-- V39_5: costs and goods in transit for the inventory true-up (docs/spec/r2b.md 3.5, 11.4).

-- Per SKU the row of v_product_cost (already the highest revision per effective_from) with the greatest
-- effective_from <= as_of, ties broken by id; joined to v_product for the names.
create function commerce.fn_sku_costs_at(entity uuid, as_of date)
    returns table
            (
                sku             text,
                name_en         text,
                name_ar         text,
                unit_cost_minor bigint,
                currency        text
            )
    language sql
    stable
    security invoker
    set search_path = commerce, public, pg_temp
as
$fn$
select distinct on (c.sku) c.sku, p.name_en, p.name_ar, c.unit_cost_minor, c.currency::text
from commerce.v_product_cost c
         join commerce.v_product p on p.id = c.product_id
where c.entity_id = entity
  and c.effective_from <= as_of
order by c.sku, c.effective_from desc, c.id desc
$fn$;

-- Units out of the warehouse but neither sold nor back on its shelf at as_of (IN_TRANSIT, PARTIAL_REFUSED,
-- RETURN_IN_TRANSIT). CONTRACT STUB: the COM lane writes the body (signature is the contract).
create function commerce.fn_goods_in_transit(entity uuid, as_of date)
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
select s.id, s.awb, null::text, 0, 0::bigint, 0::bigint, null::text
from commerce.shipment s
where s.entity_id = entity
  and false
  and s.picked_up_on <= as_of
$fn$;
