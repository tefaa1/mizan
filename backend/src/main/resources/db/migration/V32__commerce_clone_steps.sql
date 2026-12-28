-- Sandbox clone steps of the commerce tables (docs/spec/platform.md section 7, ADR-009). platform_clone_tenant() runs
-- them as the owner, in ordinal order, after the platform steps (0-999) whose tables these rows reference (legal_entity,
-- party, app_user, connector). Every id and foreign key is remapped with remap_id(); remap_id is STRICT, so null stays
-- null. last_inbox_id is remapped like the cloned webhook_inbox ids. The JSON histories hold provider event ids, which
-- are not row ids, and are copied as they are. Generated columns (awb_normalized, order_number_normalized) recompute.
-- Ordinals: product 3000, product_cost 3010, sales_order 3020, sales_order_line 3030, shipment 3040,
-- shipment_line 3050.

create or replace function public.clone_commerce_product(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into commerce.product (id, tenant_id, sku, name_en, name_ar, category, grams, tax_code, list_price_minor,
                                  currency, active, source, version, created_at, updated_at)
    select remap_id(p.id, target), target, p.sku, p.name_en, p.name_ar, p.category, p.grams, p.tax_code,
           p.list_price_minor, p.currency, p.active, p.source, p.version, p.created_at, p.updated_at
    from commerce.product p
    where p.tenant_id = seed;
end
$fn$;

create or replace function public.clone_commerce_product_cost(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into commerce.product_cost (id, tenant_id, entity_id, product_id, effective_from, revision, unit_cost_minor,
                                       currency, source, source_ref, note, created_by, created_at)
    select remap_id(c.id, target), target, remap_id(c.entity_id, target), remap_id(c.product_id, target),
           c.effective_from, c.revision, c.unit_cost_minor, c.currency, c.source, c.source_ref, c.note,
           remap_id(c.created_by, target), c.created_at
    from commerce.product_cost c
    where c.tenant_id = seed;
end
$fn$;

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
                                      last_inbox_id, version, created_at, updated_at)
    select remap_id(o.id, target), target, remap_id(o.entity_id, target), remap_id(o.connector_id, target), o.source,
           o.channel, o.external_id, o.order_number, o.ordered_at, o.ordered_on, o.payment_method, o.status,
           o.reference_only, o.currency, o.subtotal_minor, o.discount_minor, o.shipping_gross_minor,
           o.shipping_vat_minor, o.shipping_tax_code, o.tax_minor, o.total_minor, o.customer_external_id,
           o.customer_label, o.customer_name_enc, o.customer_phone_enc, o.pii_key_id, o.customer_name_bidx,
           o.customer_phone_bidx, o.ship_governorate, o.ship_city, o.tags, o.note, o.cancelled_at, o.cancel_reason,
           o.source_updated_at, remap_id(o.last_inbox_id, target), o.version, o.created_at, o.updated_at
    from commerce.sales_order o
    where o.tenant_id = seed;
end
$fn$;

create or replace function public.clone_commerce_sales_order_line(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into commerce.sales_order_line (id, tenant_id, entity_id, order_id, line_no, external_id, product_id, sku,
                                           title, qty, unit_price_minor, discount_minor, gross_minor, vat_minor,
                                           net_minor, tax_code, vat_rate_bp, grams, created_at)
    select remap_id(l.id, target), target, remap_id(l.entity_id, target), remap_id(l.order_id, target), l.line_no,
           l.external_id, remap_id(l.product_id, target), l.sku, l.title, l.qty, l.unit_price_minor,
           l.discount_minor, l.gross_minor, l.vat_minor, l.net_minor, l.tax_code, l.vat_rate_bp, l.grams,
           l.created_at
    from commerce.sales_order_line l
    where l.tenant_id = seed;
end
$fn$;

-- related_shipment_id points into the same table: the foreign key is checked at the end of the statement, after every
-- row of the tenant is in.
create or replace function public.clone_commerce_shipment(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into commerce.shipment (id, tenant_id, entity_id, order_id, connector_id, awb, kind, status,
                                   provider_party_id, carrier_party_id, related_shipment_id, related_awb, currency,
                                   initial_cod_minor, cod_history, status_history, final_cod_minor, cod_due_minor,
                                   refusal_fee_minor, return_reason, declared_weight_grams, governorate, city, zone,
                                   last_sequence, ofd_sequence, final_sequence, picked_up_on, out_for_delivery_on,
                                   delivered_on, returned_on, lost_on, last_event_at, last_event_on, reference_only,
                                   last_inbox_id, version, created_at, updated_at)
    select remap_id(s.id, target), target, remap_id(s.entity_id, target), remap_id(s.order_id, target),
           remap_id(s.connector_id, target), s.awb, s.kind, s.status, remap_id(s.provider_party_id, target),
           remap_id(s.carrier_party_id, target), remap_id(s.related_shipment_id, target), s.related_awb, s.currency,
           s.initial_cod_minor, s.cod_history, s.status_history, s.final_cod_minor, s.cod_due_minor,
           s.refusal_fee_minor, s.return_reason, s.declared_weight_grams, s.governorate, s.city, s.zone,
           s.last_sequence, s.ofd_sequence, s.final_sequence, s.picked_up_on, s.out_for_delivery_on, s.delivered_on,
           s.returned_on, s.lost_on, s.last_event_at, s.last_event_on, s.reference_only,
           remap_id(s.last_inbox_id, target), s.version, s.created_at, s.updated_at
    from commerce.shipment s
    where s.tenant_id = seed;
end
$fn$;

create or replace function public.clone_commerce_shipment_line(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into commerce.shipment_line (id, tenant_id, entity_id, shipment_id, line_no, direction, order_line_id,
                                        product_id, sku, qty, delivered_qty, gross_minor, concession_minor,
                                        delivered_gross_minor, delivered_vat_minor, delivered_net_minor, tax_code,
                                        vat_rate_bp, unit_cost_minor, cost_minor, created_at, updated_at)
    select remap_id(l.id, target), target, remap_id(l.entity_id, target), remap_id(l.shipment_id, target), l.line_no,
           l.direction, remap_id(l.order_line_id, target), remap_id(l.product_id, target), l.sku, l.qty,
           l.delivered_qty, l.gross_minor, l.concession_minor, l.delivered_gross_minor, l.delivered_vat_minor,
           l.delivered_net_minor, l.tax_code, l.vat_rate_bp, l.unit_cost_minor, l.cost_minor, l.created_at,
           l.updated_at
    from commerce.shipment_line l
    where l.tenant_id = seed;
end
$fn$;

revoke execute on function public.clone_commerce_product(uuid, uuid) from public;
revoke execute on function public.clone_commerce_product_cost(uuid, uuid) from public;
revoke execute on function public.clone_commerce_sales_order(uuid, uuid) from public;
revoke execute on function public.clone_commerce_sales_order_line(uuid, uuid) from public;
revoke execute on function public.clone_commerce_shipment(uuid, uuid) from public;
revoke execute on function public.clone_commerce_shipment_line(uuid, uuid) from public;

insert into tenant_clone_step (ordinal, module, clone_fn) values
    (3000, 'commerce', 'clone_commerce_product'),
    (3010, 'commerce', 'clone_commerce_product_cost'),
    (3020, 'commerce', 'clone_commerce_sales_order'),
    (3030, 'commerce', 'clone_commerce_sales_order_line'),
    (3040, 'commerce', 'clone_commerce_shipment'),
    (3050, 'commerce', 'clone_commerce_shipment_line');
