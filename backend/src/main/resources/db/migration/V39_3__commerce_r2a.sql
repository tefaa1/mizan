-- V39_3: customer refunds (docs/spec/r2a.md 2.6, 7.5; r2-integration 4.5 G4). DENY for portal (V9_3 default).

create table commerce.customer_refund (
    id                          uuid        primary key,
    tenant_id                   uuid        not null references tenant (id) on delete cascade,
    entity_id                   uuid        not null references legal_entity (id),
    number                      text        not null,
    order_id                    uuid        not null references commerce.sales_order (id),
    shipment_id                 uuid        not null references commerce.shipment (id),
    source                      text        not null check (source in ('STORE_WEBHOOK', 'FINANCE')),
    connector_id                uuid        null references connector (id),
    external_refund_id          text        null,
    reason                      text        not null
        check (reason in ('RETURNED_GOODS', 'DAMAGED', 'WRONG_ITEM', 'GOODWILL')),
    method                      text        null check (method in ('TRANSFER', 'STORE_CREDIT', 'ORIGINAL_PAYMENT')),
    gateway_provider_code       text        null,
    gateway_refund_ref          text        null,
    state                       text        not null
        check (state in ('REQUESTED', 'APPROVED', 'PAID', 'STORE_CREDIT', 'CANCELLED')),
    requested_on                date        not null,
    returned_on                 date        null,
    outside_return_window       boolean     not null default false,
    lines                       jsonb       not null check (jsonb_typeof(lines) = 'array'),
    shipping_refund_gross_minor bigint      not null default 0 check (shipping_refund_gross_minor >= 0),
    shipping_refund_net_minor   bigint      not null default 0 check (shipping_refund_net_minor >= 0),
    shipping_refund_vat_minor   bigint      not null default 0 check (shipping_refund_vat_minor >= 0),
    total_minor                 bigint      not null check (total_minor > 0),
    currency                    char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    payee_kind                  text        null check (payee_kind in ('BANK_ACCOUNT', 'WALLET')),
    payee_name_ciphertext       bytea       null,
    payee_account_ciphertext    bytea       null,
    payee_key_id                text        null,
    payee_hmac                  bytea       null,
    payee_last4                 text        null,
    payee_bank_name             text        null,
    payee_bic                   text        null,
    requested_by                uuid        not null references app_user (id),
    submitted_by                uuid        null references app_user (id),
    approval_request_id         uuid        null,
    approved_on                 date        null,
    payment_id                  uuid        null,
    payment_state               text        null,
    paid_on                     date        null,
    cancel_reason               text        null,
    version                     int         not null default 0,
    created_at                  timestamptz not null default now(),
    constraint customer_refund_number_key unique (tenant_id, entity_id, number),
    constraint customer_refund_external_key unique (tenant_id, connector_id, external_refund_id),
    constraint customer_refund_gateway_check check (method is distinct from 'ORIGINAL_PAYMENT'
        or (gateway_provider_code is not null and gateway_refund_ref is not null)),
    constraint customer_refund_payee_check check (method is distinct from 'TRANSFER' or state = 'REQUESTED'
        or (payee_account_ciphertext is not null and payee_key_id is not null))
);
create index customer_refund_order_idx on commerce.customer_refund (tenant_id, order_id);
create index customer_refund_state_idx on commerce.customer_refund (tenant_id, entity_id, state);
comment on table commerce.customer_refund is
    'R2a: refunds of delivered orders (PRODUCT 4.1). Payee details are AES-GCM envelopes; payables pays TRANSFER refunds.';
select platform_enable_rls('commerce.customer_refund');
select platform_enable_entity_rls('commerce.customer_refund');

-- State machine (r2a 7.5): MZ010 for any other move.
create or replace function commerce.fn_customer_refund_state_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = commerce, public, pg_temp
as
$fn$
begin
    if new.state is distinct from old.state and not (
        (old.state = 'REQUESTED' and new.state in ('APPROVED', 'STORE_CREDIT', 'PAID', 'CANCELLED'))
            or (old.state = 'APPROVED' and new.state in ('PAID', 'CANCELLED'))
            or (old.state = 'PAID' and new.state = 'APPROVED')) then
        raise exception 'refund % cannot move from % to %', old.id, old.state, new.state
            using errcode = 'MZ010',
                detail = json_build_object('subjectType', 'REFUND', 'from', old.state, 'to', new.state)::text;
    end if;
    return new;
end
$fn$;
create trigger customer_refund_state_guard
    before update of state on commerce.customer_refund
    for each row
execute function commerce.fn_customer_refund_state_guard();

create view commerce.v_customer_refund with (security_invoker = true) as
select r.tenant_id,
       r.entity_id,
       r.id,
       r.number,
       r.order_id,
       o.order_number,
       r.shipment_id,
       r.source,
       r.state,
       r.method,
       r.reason,
       r.requested_on,
       r.returned_on,
       r.outside_return_window,
       r.total_minor,
       r.currency,
       r.payee_kind,
       r.payee_last4,
       r.payee_bank_name,
       r.payee_bic,
       r.payee_name_ciphertext,
       r.payee_account_ciphertext,
       r.payee_key_id,
       r.approved_on,
       r.payment_id,
       r.payment_state,
       r.paid_on,
       r.gateway_provider_code,
       r.gateway_refund_ref,
       r.lines,
       r.version
from commerce.customer_refund r
         join commerce.sales_order o on o.id = r.order_id;
comment on view commerce.v_customer_refund is 'R2a: customer refunds (payables reads it to pay TRANSFER refunds).';

create or replace function public.clone_commerce_customer_refund(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into commerce.customer_refund (id, tenant_id, entity_id, number, order_id, shipment_id, source, connector_id,
                                          external_refund_id, reason, method, gateway_provider_code,
                                          gateway_refund_ref, state, requested_on, returned_on, outside_return_window,
                                          lines, shipping_refund_gross_minor, shipping_refund_net_minor,
                                          shipping_refund_vat_minor, total_minor, currency, payee_kind,
                                          payee_name_ciphertext, payee_account_ciphertext, payee_key_id, payee_hmac,
                                          payee_last4, payee_bank_name, payee_bic, requested_by, submitted_by,
                                          approval_request_id, approved_on, payment_id, payment_state, paid_on,
                                          cancel_reason, version, created_at)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.number, remap_id(r.order_id, target),
           remap_id(r.shipment_id, target), r.source, remap_id(r.connector_id, target), r.external_refund_id, r.reason,
           r.method, r.gateway_provider_code, r.gateway_refund_ref, r.state, r.requested_on, r.returned_on,
           r.outside_return_window,
           ledger_clone_remap_json(r.lines, target), -- each line names its order line
           r.shipping_refund_gross_minor, r.shipping_refund_net_minor,
           r.shipping_refund_vat_minor, r.total_minor, r.currency, r.payee_kind, r.payee_name_ciphertext,
           r.payee_account_ciphertext, r.payee_key_id, r.payee_hmac, r.payee_last4, r.payee_bank_name, r.payee_bic,
           remap_id(r.requested_by, target), remap_id(r.submitted_by, target),
           remap_id(r.approval_request_id, target), r.approved_on, remap_id(r.payment_id, target), r.payment_state,
           r.paid_on, r.cancel_reason, r.version, r.created_at
    from commerce.customer_refund r
    where r.tenant_id = seed;
end
$fn$;
revoke execute on function public.clone_commerce_customer_refund(uuid, uuid) from public;
insert into tenant_clone_step (ordinal, module, clone_fn) values (3950, 'commerce', 'clone_commerce_customer_refund');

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
