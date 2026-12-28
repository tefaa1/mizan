-- V39_7: prepaid payments, order attributes, landed cost and issued-document references (docs/spec/r2c.md 2.5, 3.1).
-- COM lane: clone_commerce_sales_order and clone_commerce_product_cost must copy the new columns; the weighted-average
-- rule of product_cost_landed_check (r2c 3.2) is checked in Java until the lane adds it here.

-- 1. sales_order ------------------------------------------------------------------------------------------------------
alter table commerce.sales_order
    add column payment_instrument         text        null check (payment_instrument in ('CARD', 'WALLET', 'BNPL')),
    add column ship_region                text        null,
    add column if not exists ship_city    text        null,
    add column gateway_party_id           uuid        null references party (id),
    add column payments                   jsonb       not null default '[]'::jsonb check (jsonb_typeof(payments) = 'array'),
    add column captured_minor             bigint      not null default 0,
    add column refunded_minor             bigint      not null default 0,
    add column platform_invoice_number    text        null,
    add column platform_invoice_uuid      text        null,
    add column platform_invoice_issued_at timestamptz null;
-- r2c asks (payment_method = 'COD') = (payment_instrument is null); R1 PREPAID orders carry no instrument, so the
-- merged build only forbids an instrument on COD orders (r2-contracts-notes deviation D-C3).
alter table commerce.sales_order
    add constraint sales_order_payment_instrument_check2 check (payment_method <> 'COD' or payment_instrument is null),
    add constraint sales_order_payment_check check (refunded_minor >= 0 and captured_minor >= refunded_minor);

create or replace function commerce.fn_sales_order_payments_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = commerce, public, pg_temp
as
$fn$
declare
    old_payments jsonb := case when tg_op = 'UPDATE' then old.payments else '[]'::jsonb end;
    n_old        int   := jsonb_array_length(old_payments);
    i            int;
    e            jsonb;
    refs         text[] := '{}';
    captured     bigint := 0;
    refunded     bigint := 0;
begin
    if jsonb_array_length(new.payments) < n_old then
        raise exception 'order % payments are append-only', new.id
            using errcode = 'MZ008', detail = json_build_object('rule', 'payments_append_only')::text;
    end if;
    for i in 0 .. n_old - 1
        loop
            if new.payments -> i is distinct from old_payments -> i then
                raise exception 'order % payments are append-only', new.id
                    using errcode = 'MZ008', detail = json_build_object('rule', 'payments_append_only')::text;
            end if;
        end loop;
    for e in select x from jsonb_array_elements(new.payments) x
        loop
            if not (e ? 'kind' and e ? 'transactionRef' and e ? 'amountMinor' and e ? 'currency'
                and e ? 'providerCode' and e ? 'occurredOn')
                or (e ->> 'kind') not in ('CAPTURE', 'REFUND')
                or (e ->> 'amountMinor')::bigint <= 0 then
                raise exception 'invalid payment entry on order %', new.id
                    using errcode = 'MZ032',
                        detail = json_build_object('rule', 'shape', 'transactionRef', e ->> 'transactionRef')::text;
            end if;
            if (e ->> 'transactionRef') = any (refs) then
                raise exception 'duplicate payment entry on order %', new.id
                    using errcode = 'MZ032',
                        detail = json_build_object('rule', 'duplicate', 'transactionRef', e ->> 'transactionRef')::text;
            end if;
            if (e ->> 'kind') = 'REFUND' and not exists (
                select 1 from jsonb_array_elements(new.payments) c
                where c ->> 'kind' = 'CAPTURE' and c ->> 'transactionRef' = e ->> 'parentTransactionRef') then
                raise exception 'refund without its capture on order %', new.id
                    using errcode = 'MZ032',
                        detail = json_build_object('rule', 'parent', 'transactionRef', e ->> 'transactionRef')::text;
            end if;
            refs := refs || (e ->> 'transactionRef');
            if (e ->> 'kind') = 'CAPTURE' then
                captured := captured + (e ->> 'amountMinor')::bigint;
            else
                refunded := refunded + (e ->> 'amountMinor')::bigint;
            end if;
        end loop;
    new.captured_minor := captured;
    new.refunded_minor := refunded;
    return new;
end
$fn$;
create trigger sales_order_payments_guard
    before insert or update of payments on commerce.sales_order
    for each row
execute function commerce.fn_sales_order_payments_guard();

-- 2. product_cost: LANDED rows ----------------------------------------------------------------------------------------
alter table commerce.product_cost drop constraint product_cost_source_check;
alter table commerce.product_cost add constraint product_cost_source_check
    check (source in ('SEED', 'IMPORT', 'MANUAL', 'GO_LIVE', 'LANDED'));
alter table commerce.product_cost
    add column components             jsonb  null,
    add column trigger_event_id       uuid   null,
    add column consignment_ref        text   null,
    add column previous_cost_minor    bigint null,
    add column on_hand_qty            bigint null,
    add column consignment_qty        bigint null,
    add column landed_unit_cost_minor bigint null,
    add constraint product_cost_landed_inputs_check check (source <> 'LANDED' or (previous_cost_minor is not null
        and on_hand_qty is not null and consignment_qty is not null and landed_unit_cost_minor is not null
        and trigger_event_id is not null));
create unique index product_cost_landed_source_key on commerce.product_cost (tenant_id, entity_id, product_id,
                                                                            trigger_event_id) where source = 'LANDED';

create or replace function commerce.fn_product_cost_landed_check() returns trigger
    language plpgsql
    security invoker
    set search_path = commerce, public, pg_temp
as
$fn$
declare
    sku   text := (select p.sku from commerce.product p where p.id = new.product_id);
    goods jsonb := new.components -> 'goods';
begin
    if new.components is null or goods is null
        or coalesce((new.components ->> 'landedValueMinor')::bigint, -1)
           <> coalesce((goods ->> 'valueMinor')::bigint, 0)
               + coalesce((select sum((a ->> 'allocatedMinor')::bigint)
                           from jsonb_array_elements(coalesce(new.components -> 'allocations', '[]'::jsonb)) a), 0) then
        raise exception 'landed cost of % is not balanced', sku
            using errcode = 'MZ030', detail = json_build_object('rule', 'landed_value', 'sku', sku)::text;
    end if;
    if new.consignment_qty is distinct from (goods ->> 'qty')::bigint then
        raise exception 'landed cost of % has the wrong quantity', sku
            using errcode = 'MZ030', detail = json_build_object('rule', 'quantity', 'sku', sku)::text;
    end if;
    return new;
end
$fn$;
create trigger product_cost_landed_check
    before insert on commerce.product_cost
    for each row
    when (new.source = 'LANDED')
execute function commerce.fn_product_cost_landed_check();

create or replace function commerce.fn_product_cost_landed_immutable() returns trigger
    language plpgsql
    security invoker
    set search_path = commerce, public, pg_temp
as
$fn$
begin
    raise exception 'landed cost row % is immutable', old.id
        using errcode = 'MZ008', detail = json_build_object('table', 'commerce.product_cost', 'id', old.id)::text;
end
$fn$;
create trigger product_cost_landed_immutable
    before update or delete on commerce.product_cost
    for each row
    when (old.source = 'LANDED')
execute function commerce.fn_product_cost_landed_immutable();

-- 3. Views and functions ------------------------------------------------------------------------------------------------
create view commerce.v_order_attribute with (security_invoker = true) as
select o.tenant_id,
       o.entity_id,
       o.id as order_id,
       o.order_number,
       o.channel,
       o.payment_method,
       o.payment_instrument,
       o.ship_region,
       o.ship_city,
       o.gateway_party_id,
       o.captured_minor,
       o.refunded_minor,
       o.ordered_on,
       o.status,
       o.reference_only
from commerce.sales_order o;

create view commerce.v_payment_transaction with (security_invoker = true) as
select o.tenant_id,
       o.entity_id,
       o.id                                 as order_id,
       o.order_number,
       x.seq::int                           as seq,
       (x.e ->> 'providerPartyId')::uuid    as provider_party_id,
       x.e ->> 'providerCode'               as provider_code,
       x.e ->> 'kind'                       as kind,
       x.e ->> 'paymentMethod'              as payment_method,
       x.e ->> 'transactionRef'             as transaction_ref,
       x.e ->> 'parentTransactionRef'       as parent_transaction_ref,
       (x.e ->> 'amountMinor')::bigint      as amount_minor,
       x.e ->> 'currency'                   as currency,
       (x.e ->> 'occurredOn')::date         as occurred_on,
       o.reference_only
from commerce.sales_order o
         cross join lateral jsonb_array_elements(o.payments) with ordinality as x(e, seq);

create view commerce.v_product_cost_history with (security_invoker = true) as
select c.tenant_id,
       c.entity_id,
       c.id,
       c.product_id,
       p.sku,
       c.effective_from,
       c.revision,
       c.unit_cost_minor,
       c.currency,
       c.source,
       c.source_ref,
       c.components,
       c.trigger_event_id,
       c.consignment_ref,
       c.previous_cost_minor,
       c.on_hand_qty,
       c.consignment_qty,
       c.landed_unit_cost_minor
from commerce.product_cost c
         join commerce.product p on p.id = c.product_id;

create view commerce.v_issued_document_ref with (security_invoker = true) as
select o.tenant_id,
       o.entity_id,
       o.id                                         as order_id,
       o.order_number,
       o.channel,
       'ZATCA_INVOICE'::text                        as document_kind,
       o.platform_invoice_number                    as document_number,
       o.platform_invoice_uuid                      as document_uuid,
       (o.platform_invoice_issued_at at time zone e.time_zone)::date as issued_on,
       o.total_minor,
       o.currency,
       o.ordered_on
from commerce.sales_order o
         join public.legal_entity e on e.id = o.entity_id
where o.platform_invoice_number is not null;

-- The cost in force on p_on: greatest effective_from <= p_on, then the greatest revision; null when none.
create function commerce.fn_unit_cost(p_entity uuid, p_sku text, p_on date) returns bigint
    language sql
    stable
    security invoker
    set search_path = pg_catalog, public
as
$fn$
select c.unit_cost_minor
from commerce.product_cost c
         join commerce.product p on p.id = c.product_id
where c.entity_id = p_entity
  and p.sku = p_sku
  and c.effective_from <= p_on
order by c.effective_from desc, c.revision desc
limit 1
$fn$;

-- Views are read-only for the application (schema default privileges would grant writes on new views).
do $views$
declare
    v text;
begin
    for v in select format('%I.%I', schemaname, viewname) from pg_views where schemaname = 'commerce'
        loop
            execute format('revoke insert, update, delete, truncate on %s from mizan_app', v);
        end loop;
end
$views$;
