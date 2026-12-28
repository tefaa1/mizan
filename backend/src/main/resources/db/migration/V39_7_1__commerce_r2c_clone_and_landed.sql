-- V39_7_1: COM lane follow-ups of V39_7 (docs/spec/r2-contracts-notes.md section 4; r2c 2.5, 3.2).
--   1. clone_commerce_sales_order and clone_commerce_product_cost copy the R2c columns (same names, same registry rows
--      3010 and 3020); the payments array's providerPartyId is remapped.
--   2. product_cost_landed_check also checks the weighted average (rule weighted_average, MZ030):
--      unit_cost = round_half_up((on_hand * previous + landedValue) / (on_hand + qty)) in numeric.
--   3. product_cost_landed_immutable lets the tenant cascade (sandbox delete) through: a delete fired by the foreign
--      key cascade runs at trigger depth > 1.

create or replace function public.clone_commerce_sales_order(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into commerce.sales_order (id, tenant_id, entity_id, connector_id, source, channel, external_id,
                                      order_number, ordered_at, ordered_on, payment_method, status, reference_only,
                                      currency, subtotal_minor, discount_minor, shipping_gross_minor,
                                      shipping_vat_minor, shipping_tax_code, tax_minor, total_minor,
                                      customer_external_id, customer_label, customer_name_enc, customer_phone_enc,
                                      pii_key_id, customer_name_bidx, customer_phone_bidx, ship_governorate,
                                      ship_city, tags, note, cancelled_at, cancel_reason, source_updated_at,
                                      last_inbox_id, version, created_at, updated_at, payment_instrument, ship_region,
                                      gateway_party_id, payments, platform_invoice_number, platform_invoice_uuid,
                                      platform_invoice_issued_at)
    select remap_id(o.id, target), target, remap_id(o.entity_id, target), remap_id(o.connector_id, target), o.source,
           o.channel, o.external_id, o.order_number, o.ordered_at, o.ordered_on, o.payment_method, o.status,
           o.reference_only, o.currency, o.subtotal_minor, o.discount_minor, o.shipping_gross_minor,
           o.shipping_vat_minor, o.shipping_tax_code, o.tax_minor, o.total_minor, o.customer_external_id,
           o.customer_label, o.customer_name_enc, o.customer_phone_enc, o.pii_key_id, o.customer_name_bidx,
           o.customer_phone_bidx, o.ship_governorate, o.ship_city, o.tags, o.note, o.cancelled_at, o.cancel_reason,
           o.source_updated_at, remap_id(o.last_inbox_id, target), o.version, o.created_at, o.updated_at,
           o.payment_instrument, o.ship_region, remap_id(o.gateway_party_id, target),
           coalesce((select jsonb_agg(case
                                          when x.e ? 'providerPartyId' and x.e ->> 'providerPartyId' is not null
                                              then jsonb_set(x.e, '{providerPartyId}', to_jsonb(
                                                  remap_id((x.e ->> 'providerPartyId')::uuid, target)::text))
                                          else x.e end order by x.n)
                     from jsonb_array_elements(o.payments) with ordinality as x(e, n)), '[]'::jsonb),
           o.platform_invoice_number, o.platform_invoice_uuid, o.platform_invoice_issued_at
    from commerce.sales_order o
    where o.tenant_id = seed;
end
$fn$;
revoke execute on function public.clone_commerce_sales_order(uuid, uuid) from public;

create or replace function public.clone_commerce_product_cost(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into commerce.product_cost (id, tenant_id, entity_id, product_id, effective_from, revision, unit_cost_minor,
                                       currency, source, source_ref, note, created_by, created_at, components,
                                       trigger_event_id, consignment_ref, previous_cost_minor, on_hand_qty,
                                       consignment_qty, landed_unit_cost_minor)
    select remap_id(c.id, target), target, remap_id(c.entity_id, target), remap_id(c.product_id, target),
           c.effective_from, c.revision, c.unit_cost_minor, c.currency, c.source, ledger_clone_remap_key(c.source_ref, target), c.note,
           remap_id(c.created_by, target), c.created_at, ledger_clone_remap_json(c.components, target), remap_id(c.trigger_event_id, target),
           c.consignment_ref, c.previous_cost_minor, c.on_hand_qty, c.consignment_qty, c.landed_unit_cost_minor
    from commerce.product_cost c
    where c.tenant_id = seed;
end
$fn$;
revoke execute on function public.clone_commerce_product_cost(uuid, uuid) from public;

create or replace function commerce.fn_product_cost_landed_check() returns trigger
    language plpgsql
    security invoker
    set search_path = commerce, public, pg_temp
as
$fn$
declare
    sku      text   := (select p.sku from commerce.product p where p.id = new.product_id);
    goods    jsonb  := new.components -> 'goods';
    landed   bigint := (new.components ->> 'landedValueMinor')::bigint;
    expected bigint;
begin
    if new.components is null or goods is null
        or coalesce(landed, -1)
           <> coalesce((goods ->> 'valueMinor')::bigint, 0)
               + coalesce((select sum((a ->> 'allocatedMinor')::bigint)
                           from jsonb_array_elements(coalesce(new.components -> 'allocations', '[]'::jsonb)) a), 0) then
        raise exception 'landed cost of % is not balanced', sku
            using errcode = 'MZ030', detail = json_build_object('rule', 'landed_value', 'sku', sku)::text;
    end if;
    if new.consignment_qty is distinct from (goods ->> 'qty')::bigint or new.consignment_qty <= 0 then
        raise exception 'landed cost of % has the wrong quantity', sku
            using errcode = 'MZ030', detail = json_build_object('rule', 'quantity', 'sku', sku)::text;
    end if;
    expected := round((new.on_hand_qty::numeric * new.previous_cost_minor + landed)
                          / (new.on_hand_qty + new.consignment_qty), 0);
    if new.unit_cost_minor is distinct from expected then
        raise exception 'landed cost of % is not the weighted average (% expected)', sku, expected
            using errcode = 'MZ030', detail = json_build_object('rule', 'weighted_average', 'sku', sku)::text;
    end if;
    return new;
end
$fn$;

create or replace function commerce.fn_product_cost_landed_immutable() returns trigger
    language plpgsql
    security invoker
    set search_path = commerce, public, pg_temp
as
$fn$
begin
    if tg_op = 'DELETE' and pg_trigger_depth() > 1 then
        return old;
    end if;
    raise exception 'landed cost row % is immutable', old.id
        using errcode = 'MZ008', detail = json_build_object('table', 'commerce.product_cost', 'id', old.id)::text;
end
$fn$;
