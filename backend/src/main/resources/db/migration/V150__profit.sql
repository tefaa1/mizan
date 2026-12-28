-- V150: profitability (docs/spec/r2c.md 2.11, 3.1). One table: order_margin, rewritten per order.

create schema profit;
grant usage on schema profit to mizan_app;
alter default privileges in schema profit grant select, insert, update, delete on tables to mizan_app;

create table profit.order_margin (
    id                uuid        primary key,
    tenant_id         uuid        not null references tenant (id) on delete cascade,
    entity_id         uuid        not null references legal_entity (id),
    order_key         text        not null,
    order_id          uuid        null,
    order_number      text        null,
    line_key          text        not null,
    sku               text        null,
    component         text        not null check (component in ('REVENUE', 'RETURNS', 'COGS', 'SHIPPING_FEE',
                                                                'RETURN_FEE', 'COD_FEE', 'PAYMENT_FEE', 'PLATFORM_FEE',
                                                                'MARKETPLACE_FEE', 'CHARGEBACK', 'AD_SPEND', 'OTHER')),
    provenance        text        not null,
    amount_minor      bigint      not null,
    currency          char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    channel           text        not null check (channel in ('SHOPIFY', 'SALLA', 'SOUQLY')),
    provider_party_id uuid        null,
    carrier_party_id  uuid        null,
    payment_method    text        not null check (payment_method in ('COD', 'CARD', 'WALLET', 'BNPL', 'MARKETPLACE')),
    payment_class     text        not null check (payment_class in ('COD', 'PREPAID')),
    region            text        null,
    outcome           text        not null check (outcome in ('PENDING', 'DELIVERED', 'PARTIAL', 'EXCHANGE', 'RTO',
                                                              'LOST', 'CANCELLED')),
    order_date        date        not null,
    outcome_date      date        null,
    qty               int         not null default 0,
    delivered_qty     int         not null default 0,
    sources           jsonb       not null default '[]'::jsonb check (jsonb_typeof(sources) = 'array'),
    computed_at       timestamptz not null,
    constraint order_margin_grain_key unique (tenant_id, entity_id, order_key, line_key, component),
    constraint order_margin_provenance_check check (provenance in ('ACTUAL', 'ESTIMATED', 'ALLOCATED') and (provenance = 'ALLOCATED') = (component = 'AD_SPEND')),
    constraint order_margin_sign_check check ((component <> 'REVENUE' or amount_minor >= 0)
        and (component <> 'AD_SPEND' or amount_minor <= 0)),
    constraint order_margin_sku_check check (sku is not null or order_key like 'UNALLOCATED:%')
);
create index order_margin_date_idx on profit.order_margin (tenant_id, entity_id, order_date);
create index order_margin_sku_idx on profit.order_margin (tenant_id, entity_id, sku);
create index order_margin_order_idx on profit.order_margin (tenant_id, entity_id, order_id);
comment on table profit.order_margin is 'R2c: contribution margin per order line and component.';
select platform_enable_rls('profit.order_margin');
select platform_enable_entity_rls('profit.order_margin');

create view profit.v_order_margin with (security_invoker = true) as
select m.tenant_id,
       m.entity_id,
       m.id,
       m.order_key,
       m.order_id,
       m.order_number,
       m.line_key,
       m.sku,
       m.component,
       m.provenance,
       m.amount_minor,
       m.currency,
       m.channel,
       m.provider_party_id,
       m.carrier_party_id,
       m.payment_method,
       m.payment_class,
       m.region,
       m.outcome,
       m.order_date,
       m.outcome_date,
       m.qty,
       m.delivered_qty,
       m.computed_at
from profit.order_margin m;

create function public.clone_profit_order_margin(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into profit.order_margin (id, tenant_id, entity_id, order_key, order_id, order_number, line_key, sku,
                                     component, provenance, amount_minor, currency, channel, provider_party_id,
                                     carrier_party_id, payment_method, payment_class, region, outcome, order_date,
                                     outcome_date, qty, delivered_qty, sources, computed_at)
    select remap_id(m.id, target), target, remap_id(m.entity_id, target),
           case when m.order_key like 'ORDER:%' then 'ORDER:' || remap_id(m.order_id, target)::text else m.order_key end,
           remap_id(m.order_id, target), m.order_number,
           case when m.order_key like 'ORDER:%' and m.line_key ~ '^[0-9a-f-]{36}$'
                    then remap_id(m.line_key::uuid, target)::text else m.line_key end,
           m.sku, m.component, m.provenance, m.amount_minor, m.currency, m.channel,
           remap_id(m.provider_party_id, target), remap_id(m.carrier_party_id, target), m.payment_method,
           m.payment_class, m.region, m.outcome, m.order_date, m.outcome_date, m.qty, m.delivered_qty,
           ledger_clone_remap_json(m.sources, target),
           m.computed_at
    from profit.order_margin m
    where m.tenant_id = seed;
end
$fn$;
revoke execute on function public.clone_profit_order_margin(uuid, uuid) from public;
insert into tenant_clone_step (ordinal, module, clone_fn) values (15000, 'profit', 'clone_profit_order_margin');

-- Views are read-only for the application (schema default privileges would grant writes on new views).
do $views$
declare
    v text;
begin
    for v in select format('%I.%I', schemaname, viewname) from pg_views where schemaname = 'profit'
        loop
            execute format('revoke insert, update, delete, truncate on %s from mizan_app', v);
        end loop;
end
$views$;
