-- Commerce sync (PRODUCT module 3, SPEC 5.3): the order-level subledger mirrored from the store (SHOPIFY_MOCK) and the
-- courier feeds (COURIER_FEED_MOCK). Design: docs/spec/commerce.md. Views (the SQL contract) are in V31, clone steps in
-- V32.
--
-- Conventions of this schema:
--   * every table has tenant_id (tenant RLS); entity-owned tables also entity_id (restrictive entity RLS) and child rows
--     repeat their parent's entity_id, enforced by composite foreign keys (id, entity_id);
--   * money is bigint minor units plus an ISO 4217 currency;
--   * created_at / updated_at are wall-clock stamps supplied by the application (AppClock.instant()), never defaulted
--     here: business SQL never calls now() or current_date (ADR-006);
--   * the application role gets SELECT, INSERT, UPDATE; DELETE only where a store edit replaces order lines; the
--     append-only product_cost has no UPDATE.

-- 1. Schema and privileges ---------------------------------------------------------------------------------------------
create schema if not exists commerce;
comment on schema commerce is
    'Commerce sync: orders, order lines, shipments (COD history, per-line delivered quantities), products and costs.';

grant usage on schema commerce to mizan_app;
-- V1's default privileges cover the public schema only. No DELETE by default: see the grants at the end.
alter default privileges in schema commerce grant select, insert, update on tables to mizan_app;

-- 2. Reference normalisation -------------------------------------------------------------------------------------------
-- The comparison form of an AWB or an order number: NFKC, Arabic-Indic and extended Arabic-Indic digits to ASCII,
-- everything except ASCII letters and digits removed, upper case; an empty result is null. 'ne-720 410 7825' and
-- 'NE7204107825' compare equal, '#SB7510' becomes 'SB7510'. Java twin: app.mizan.commerce.Awb.normalize (the contract
-- IT compares them). Settlement, intake and banking use the same rule for statement references.
create function commerce.fn_normalize_awb(awb text) returns text
    language sql
    immutable
    strict
    parallel safe
return nullif(upper(regexp_replace(
        translate(normalize(awb, nfkc), '٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹', '01234567890123456789'),
        '[^0-9A-Za-z]+', '', 'g')), '');

comment on function commerce.fn_normalize_awb(text) is
    'Comparison form of an AWB or order reference: NFKC, Arabic digits to ASCII, only [A-Z0-9], upper case, '
    '"" -> null. Java twin: app.mizan.commerce.Awb.normalize.';

-- 3. Catalog -----------------------------------------------------------------------------------------------------------
-- Products are tenant-wide (one SKU master for every legal entity of the tenant); costs are per entity.
create table commerce.product (
    id               uuid        primary key,
    tenant_id        uuid        not null references tenant (id) on delete cascade,
    sku              text        not null check (length(sku) between 1 and 64 and sku = upper(btrim(sku))),
    name_en          text        not null check (length(btrim(name_en)) > 0),
    name_ar          text        null,
    category         text        null check (category ~ '^[A-Z][A-Z0-9_]*$'),
    grams            int         null check (grams >= 0),
    tax_code         text        null,
    list_price_minor bigint      null check (list_price_minor >= 0),
    currency         char(3)     null check (currency ~ '^[A-Z]{3}$'),
    active           boolean     not null default true,
    source           text        not null check (source in ('SEED', 'IMPORT', 'WEBHOOK', 'MANUAL')),
    version          int         not null default 0 check (version >= 0),
    created_at       timestamptz not null,
    updated_at       timestamptz not null,
    unique (tenant_id, sku),
    check ((list_price_minor is null) = (currency is null))
);
select platform_enable_rls('commerce.product');

comment on table commerce.product is 'Tenant-wide SKU master. Rows are never deleted; inactive products keep history.';
comment on column commerce.product.id is 'Product id (UUIDv7).';
comment on column commerce.product.tenant_id is 'Owning tenant (RLS).';
comment on column commerce.product.sku is 'Stock keeping unit, canonical upper case, unique per tenant.';
comment on column commerce.product.name_en is 'English product name.';
comment on column commerce.product.name_ar is 'Arabic product name (rendered with dir="auto").';
comment on column commerce.product.category is 'Catalog category code, e.g. CLEANSER, SET.';
comment on column commerce.product.grams is 'Shipping weight of one unit in grams (without packaging).';
comment on column commerce.product.tax_code is 'Default tax code of the SKU (e.g. EG-VAT-14); order lines carry their own.';
comment on column commerce.product.list_price_minor is 'VAT-inclusive shelf price in minor units (informational).';
comment on column commerce.product.currency is 'Currency of list_price_minor.';
comment on column commerce.product.active is 'False when the SKU is discontinued.';
comment on column commerce.product.source is 'How the product was created: SEED, IMPORT, WEBHOOK (unknown SKU on an order), MANUAL.';
comment on column commerce.product.version is 'Optimistic concurrency counter, bumped on every update.';
comment on column commerce.product.created_at is 'Wall-clock creation time (application supplied).';
comment on column commerce.product.updated_at is 'Wall-clock time of the last update (application supplied).';

-- Standard unit costs, effective-dated per legal entity. Append-only: a correction for the same effective date is the
-- next revision; v_product_cost shows the latest revision of each date and derives effective_to.
create table commerce.product_cost (
    id              uuid        primary key,
    tenant_id       uuid        not null references tenant (id) on delete cascade,
    entity_id       uuid        not null references legal_entity (id),
    product_id      uuid        not null references commerce.product (id),
    effective_from  date        not null,
    revision        int         not null default 1 check (revision >= 1),
    unit_cost_minor bigint      not null check (unit_cost_minor >= 0),
    currency        char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    source          text        not null check (source in ('SEED', 'IMPORT', 'MANUAL', 'GO_LIVE')),
    source_ref      text        null,
    note            text        null,
    created_by      uuid        null references app_user (id),
    created_at      timestamptz not null,
    unique (tenant_id, entity_id, product_id, effective_from, revision)
);
select platform_enable_rls('commerce.product_cost');
select platform_enable_entity_rls('commerce.product_cost');

comment on table commerce.product_cost is
    'Append-only standard unit costs per legal entity and SKU, effective-dated; corrections are new revisions.';
comment on column commerce.product_cost.id is 'Cost row id (UUIDv7).';
comment on column commerce.product_cost.tenant_id is 'Owning tenant (RLS).';
comment on column commerce.product_cost.entity_id is 'Legal entity whose cost this is (entity RLS).';
comment on column commerce.product_cost.product_id is 'The product.';
comment on column commerce.product_cost.effective_from is 'First business date the cost applies to.';
comment on column commerce.product_cost.revision is 'Correction counter for the same effective_from; the highest wins.';
comment on column commerce.product_cost.unit_cost_minor is 'Standard cost of one unit in minor units of currency.';
comment on column commerce.product_cost.currency is 'Currency of the cost (the entity''s functional currency).';
comment on column commerce.product_cost.source is 'SEED, IMPORT (SKU cost import), MANUAL or GO_LIVE.';
comment on column commerce.product_cost.source_ref is 'Reference of the source, e.g. an import file id.';
comment on column commerce.product_cost.note is 'Free-text reason, e.g. for a correction.';
comment on column commerce.product_cost.created_by is 'User who recorded the cost (null for system imports).';
comment on column commerce.product_cost.created_at is 'Wall-clock creation time (application supplied).';

-- 4. Orders ------------------------------------------------------------------------------------------------------------
create table commerce.sales_order (
    id                      uuid        primary key,
    tenant_id               uuid        not null references tenant (id) on delete cascade,
    entity_id               uuid        not null references legal_entity (id),
    connector_id            uuid        null references connector (id),
    source                  text        not null check (source in ('WEBHOOK', 'BACKFILL', 'SEED')),
    channel                 text        not null check (channel ~ '^[A-Z][A-Z0-9_]*$'),
    external_id             text        not null check (length(external_id) between 1 and 64),
    order_number            text        not null check (length(btrim(order_number)) between 1 and 64),
    order_number_normalized text        generated always as (commerce.fn_normalize_awb(order_number)) stored,
    ordered_at              timestamptz not null,
    ordered_on              date        not null,
    payment_method          text        not null check (payment_method in ('COD', 'PREPAID')),
    status                  text        not null check (status in ('OPEN', 'SHIPPED', 'DELIVERED',
                                                                   'PARTIALLY_DELIVERED', 'RETURNED', 'LOST',
                                                                   'CANCELLED')),
    reference_only          boolean     not null,
    currency                char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    subtotal_minor          bigint      not null check (subtotal_minor >= 0),
    discount_minor          bigint      not null default 0 check (discount_minor >= 0),
    shipping_gross_minor    bigint      not null default 0 check (shipping_gross_minor >= 0),
    shipping_vat_minor      bigint      not null default 0 check (shipping_vat_minor >= 0),
    shipping_tax_code       text        null,
    tax_minor               bigint      not null check (tax_minor >= 0),
    total_minor             bigint      not null check (total_minor >= 0),
    customer_external_id    text        null,
    customer_label          text        null check (length(customer_label) <= 64),
    customer_name_enc       bytea       null,
    customer_phone_enc      bytea       null,
    pii_key_id              text        null,
    customer_name_bidx      bytea       null check (length(customer_name_bidx) = 32),
    customer_phone_bidx     bytea       null check (length(customer_phone_bidx) = 32),
    ship_governorate        text        null,
    ship_city               text        null,
    tags                    text[]      not null default '{}',
    note                    text        null,
    cancelled_at            timestamptz null,
    cancel_reason           text        null,
    source_updated_at       timestamptz not null,
    last_inbox_id           uuid        null,
    version                 int         not null default 0 check (version >= 0),
    created_at              timestamptz not null,
    updated_at              timestamptz not null,
    unique (tenant_id, entity_id, channel, external_id),
    unique (tenant_id, entity_id, channel, order_number),
    unique (id, entity_id),
    check (order_number_normalized is not null),
    check (total_minor = subtotal_minor + shipping_gross_minor),
    check (shipping_vat_minor <= shipping_gross_minor),
    check ((status = 'CANCELLED') = (cancelled_at is not null)),
    check ((customer_name_enc is null and customer_phone_enc is null) or pii_key_id is not null)
);
create index sales_order_list_idx on commerce.sales_order (tenant_id, entity_id, ordered_at desc, id desc);
create index sales_order_number_idx on commerce.sales_order (tenant_id, order_number_normalized);
create index sales_order_status_idx on commerce.sales_order (tenant_id, entity_id, status);
create index sales_order_phone_bidx_idx on commerce.sales_order (tenant_id, customer_phone_bidx)
    where customer_phone_bidx is not null;
select platform_enable_rls('commerce.sales_order');
select platform_enable_entity_rls('commerce.sales_order');

comment on table commerce.sales_order is
    'Store orders (Shopify-shaped). reference_only orders are dated before the entity''s cut-over and never post.';
comment on column commerce.sales_order.id is 'Order id (UUIDv7).';
comment on column commerce.sales_order.tenant_id is 'Owning tenant (RLS).';
comment on column commerce.sales_order.entity_id is 'Legal entity that sold the order (connector config entityId, else the primary entity).';
comment on column commerce.sales_order.connector_id is 'Store connector the order came from (null for backfill and seed rows).';
comment on column commerce.sales_order.source is 'WEBHOOK (store events), BACKFILL (cut-over reference orders) or SEED.';
comment on column commerce.sales_order.channel is 'Sales channel code, SHOPIFY in R1 (profitability rolls up by it).';
comment on column commerce.sales_order.external_id is 'The store''s order id (Shopify id, 13 digits as text).';
comment on column commerce.sales_order.order_number is 'Store order number without the leading #, e.g. SB7510.';
comment on column commerce.sales_order.order_number_normalized is 'commerce.fn_normalize_awb(order_number): the matching key for statements.';
comment on column commerce.sales_order.ordered_at is 'Order time from the store (created_at).';
comment on column commerce.sales_order.ordered_on is 'Order date in the entity''s time zone; compared with the cut-over date.';
comment on column commerce.sales_order.payment_method is 'COD (cash on delivery) or PREPAID.';
comment on column commerce.sales_order.status is 'Order status projection: OPEN, SHIPPED, DELIVERED, PARTIALLY_DELIVERED, RETURNED, LOST, CANCELLED.';
comment on column commerce.sales_order.reference_only is 'True when ordered_on is before the entity''s cut-over date: kept for matching, never posts.';
comment on column commerce.sales_order.currency is 'Order currency (ISO 4217).';
comment on column commerce.sales_order.subtotal_minor is 'Sum of the line gross amounts after discounts, VAT included.';
comment on column commerce.sales_order.discount_minor is 'Total discounts already deducted from subtotal_minor (informational).';
comment on column commerce.sales_order.shipping_gross_minor is 'Shipping charged to the customer, VAT included.';
comment on column commerce.sales_order.shipping_vat_minor is 'VAT contained in shipping_gross_minor.';
comment on column commerce.sales_order.shipping_tax_code is 'Tax code of the shipping charge (e.g. EG-VAT-14).';
comment on column commerce.sales_order.tax_minor is 'Total VAT of the order (lines and shipping).';
comment on column commerce.sales_order.total_minor is 'Order total = subtotal_minor + shipping_gross_minor.';
comment on column commerce.sales_order.customer_external_id is 'The store''s customer id (not personal data by itself).';
comment on column commerce.sales_order.customer_label is 'Masked display label (initials and the last 3 phone digits); the only customer text the API returns in R1.';
comment on column commerce.sales_order.customer_name_enc is 'AES-256-GCM envelope of the customer name: nonce(12) || ciphertext || tag(16).';
comment on column commerce.sales_order.customer_phone_enc is 'AES-256-GCM envelope of the customer phone (E.164).';
comment on column commerce.sales_order.pii_key_id is 'Id of the data key that encrypted the envelopes (rotation).';
comment on column commerce.sales_order.customer_name_bidx is 'HMAC-SHA256 blind index of the normalised name (equality matching only).';
comment on column commerce.sales_order.customer_phone_bidx is 'HMAC-SHA256 blind index of the E.164 phone (duplicates and matching).';
comment on column commerce.sales_order.ship_governorate is 'Shipping governorate (province), used for zones and regional profitability.';
comment on column commerce.sales_order.ship_city is 'Shipping city.';
comment on column commerce.sales_order.tags is 'Store tags of the order.';
comment on column commerce.sales_order.note is 'Store note of the order.';
comment on column commerce.sales_order.cancelled_at is 'Cancellation time from the store; set exactly when status is CANCELLED.';
comment on column commerce.sales_order.cancel_reason is 'Store cancel reason, e.g. customer.';
comment on column commerce.sales_order.source_updated_at is 'Store updated_at of the last applied event: the source-ordering guard for order topics.';
comment on column commerce.sales_order.last_inbox_id is 'webhook_inbox row of the last applied event (provenance; no foreign key).';
comment on column commerce.sales_order.version is 'Optimistic concurrency counter, bumped on every update.';
comment on column commerce.sales_order.created_at is 'Wall-clock creation time (application supplied).';
comment on column commerce.sales_order.updated_at is 'Wall-clock time of the last update (application supplied).';

create table commerce.sales_order_line (
    id               uuid        primary key,
    tenant_id        uuid        not null references tenant (id) on delete cascade,
    entity_id        uuid        not null references legal_entity (id),
    order_id         uuid        not null,
    line_no          int         not null check (line_no >= 1),
    external_id      text        null,
    product_id       uuid        null references commerce.product (id),
    sku              text        not null check (length(sku) between 1 and 64),
    title            text        not null,
    qty              int         not null check (qty > 0),
    unit_price_minor bigint      not null check (unit_price_minor >= 0),
    discount_minor   bigint      not null default 0 check (discount_minor >= 0),
    gross_minor      bigint      not null check (gross_minor >= 0),
    vat_minor        bigint      not null check (vat_minor >= 0),
    net_minor        bigint      not null check (net_minor >= 0),
    tax_code         text        not null,
    vat_rate_bp      int         not null check (vat_rate_bp between 0 and 10000),
    grams            int         null check (grams >= 0),
    created_at       timestamptz not null,
    unique (order_id, line_no),
    unique (id, entity_id),
    foreign key (order_id, entity_id) references commerce.sales_order (id, entity_id),
    check (gross_minor = unit_price_minor * qty - discount_minor),
    check (net_minor = gross_minor - vat_minor)
);
create unique index sales_order_line_external_idx on commerce.sales_order_line (order_id, external_id)
    where external_id is not null;
create index sales_order_line_product_idx on commerce.sales_order_line (tenant_id, product_id)
    where product_id is not null;
select platform_enable_rls('commerce.sales_order_line');
select platform_enable_entity_rls('commerce.sales_order_line');

comment on table commerce.sales_order_line is
    'Order lines as sold. Replaced only by a store edit before the first shipment; shipped and delivered quantities live in shipment_line.';
comment on column commerce.sales_order_line.id is 'Order line id (UUIDv7).';
comment on column commerce.sales_order_line.tenant_id is 'Owning tenant (RLS).';
comment on column commerce.sales_order_line.entity_id is 'Legal entity of the order (same as the order; composite foreign key).';
comment on column commerce.sales_order_line.order_id is 'The order.';
comment on column commerce.sales_order_line.line_no is 'Line position, 1-based, in store order.';
comment on column commerce.sales_order_line.external_id is 'The store''s line item id.';
comment on column commerce.sales_order_line.product_id is 'Catalog product of the SKU (null only if the SKU could not be resolved).';
comment on column commerce.sales_order_line.sku is 'SKU as sold (canonical upper case).';
comment on column commerce.sales_order_line.title is 'Line title from the store.';
comment on column commerce.sales_order_line.qty is 'Ordered quantity.';
comment on column commerce.sales_order_line.unit_price_minor is 'VAT-inclusive unit price before discounts.';
comment on column commerce.sales_order_line.discount_minor is 'Discount allocated to the line (whole line).';
comment on column commerce.sales_order_line.gross_minor is 'Line total after discount, VAT included = unit_price_minor * qty - discount_minor.';
comment on column commerce.sales_order_line.vat_minor is 'VAT contained in gross_minor (from the store''s tax lines).';
comment on column commerce.sales_order_line.net_minor is 'gross_minor - vat_minor.';
comment on column commerce.sales_order_line.tax_code is 'Tax code of the line, e.g. EG-VAT-14.';
comment on column commerce.sales_order_line.vat_rate_bp is 'VAT rate in basis points (1400 = 14%).';
comment on column commerce.sales_order_line.grams is 'Weight of one unit in grams as reported by the store.';
comment on column commerce.sales_order_line.created_at is 'Wall-clock creation time (application supplied).';

-- 5. Shipments ---------------------------------------------------------------------------------------------------------
-- One row per AWB. status is the physical status from the courier feed (state machine in docs/spec/commerce.md 6.1);
-- the money state is a projection (commerce.v_shipment.money_state), never stored.
--
-- cod_history: JSON array of COD changes, one object per change, ordered by seq:
--   {"seq": int, "source": "COURIER_DASHBOARD" | "STATUS_EVENT" | <feed source>, "oldMinor": long, "newMinor": long,
--    "changedAt": ISO-8601 instant, "reason": text | null, "providerEventId": text | null}
-- status_history: JSON array of courier status events, ordered by seq:
--   {"seq": int, "status": text, "occurredAt": ISO-8601 instant, "codAmountMinor": long | null,
--    "providerEventId": text | null, "applied": boolean}
create table commerce.shipment (
    id                    uuid        primary key,
    tenant_id             uuid        not null references tenant (id) on delete cascade,
    entity_id             uuid        not null references legal_entity (id),
    order_id              uuid        not null,
    connector_id          uuid        null references connector (id),
    awb                   text        not null check (length(btrim(awb)) between 1 and 64),
    awb_normalized        text        generated always as (commerce.fn_normalize_awb(awb)) stored,
    kind                  text        not null check (kind in ('FORWARD', 'EXCHANGE', 'RETURN_PICKUP',
                                                               'CASH_COLLECTION')),
    status                text        not null check (status in ('CREATED', 'IN_TRANSIT', 'OUT_FOR_DELIVERY',
                                                                 'DELIVERED', 'PARTIALLY_DELIVERED', 'RETURNED',
                                                                 'LOST', 'CANCELLED')),
    provider_party_id     uuid        null references party (id),
    carrier_party_id      uuid        null references party (id),
    related_shipment_id   uuid        null references commerce.shipment (id),
    related_awb           text        null,
    currency              char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    initial_cod_minor     bigint      null,
    cod_history           jsonb       not null default '[]'::jsonb check (jsonb_typeof(cod_history) = 'array'),
    status_history        jsonb       not null default '[]'::jsonb check (jsonb_typeof(status_history) = 'array'),
    final_cod_minor       bigint      null,
    cod_due_minor         bigint      null,
    refusal_fee_minor     bigint      null check (refusal_fee_minor >= 0),
    return_reason         text        null check (return_reason ~ '^[A-Z][A-Z0-9_]*$'),
    declared_weight_grams int         null check (declared_weight_grams >= 0),
    governorate           text        null,
    city                  text        null,
    zone                  text        null,
    last_sequence         int         not null default 0 check (last_sequence >= 0),
    ofd_sequence          int         null check (ofd_sequence > 0),
    final_sequence        int         null check (final_sequence > 0),
    picked_up_on          date        null,
    out_for_delivery_on   date        null,
    delivered_on          date        null,
    returned_on           date        null,
    lost_on               date        null,
    last_event_at         timestamptz null,
    last_event_on         date        null,
    reference_only        boolean     not null,
    last_inbox_id         uuid        null,
    version               int         not null default 0 check (version >= 0),
    created_at            timestamptz not null,
    updated_at            timestamptz not null,
    unique (tenant_id, entity_id, awb_normalized),
    unique (id, entity_id),
    foreign key (order_id, entity_id) references commerce.sales_order (id, entity_id),
    check (awb_normalized is not null),
    check (related_shipment_id is null or related_shipment_id <> id),
    check (status in ('CREATED', 'CANCELLED')
        or (provider_party_id is not null and carrier_party_id is not null and initial_cod_minor is not null)),
    check (status not in ('DELIVERED', 'PARTIALLY_DELIVERED') or (delivered_on is not null and final_sequence is not null)),
    check (status <> 'RETURNED' or (returned_on is not null and final_sequence is not null)),
    check (status <> 'LOST' or lost_on is not null),
    check (cod_due_minor is null or status in ('DELIVERED', 'PARTIALLY_DELIVERED', 'RETURNED')),
    check (final_sequence is null or final_sequence <= last_sequence),
    check (ofd_sequence is null or ofd_sequence <= last_sequence)
);
create index shipment_order_idx on commerce.shipment (order_id);
create index shipment_list_idx on commerce.shipment (tenant_id, entity_id, id desc);
create index shipment_status_idx on commerce.shipment (tenant_id, entity_id, status);
create index shipment_provider_idx on commerce.shipment (tenant_id, provider_party_id, delivered_on);
create index shipment_related_idx on commerce.shipment (related_shipment_id) where related_shipment_id is not null;
select platform_enable_rls('commerce.shipment');
select platform_enable_entity_rls('commerce.shipment');

comment on table commerce.shipment is
    'Courier shipments, one per AWB: physical status, COD history and dates. Money state is the projection v_shipment.money_state.';
comment on column commerce.shipment.id is 'Shipment id (UUIDv7); business events of the shipment use it in their key.';
comment on column commerce.shipment.tenant_id is 'Owning tenant (RLS).';
comment on column commerce.shipment.entity_id is 'Legal entity of the order (same as the order; composite foreign key).';
comment on column commerce.shipment.order_id is 'The order the shipment belongs to (exchanges and return pickups too).';
comment on column commerce.shipment.connector_id is 'Courier feed connector of the last applied courier event.';
comment on column commerce.shipment.awb is 'Air waybill number as received.';
comment on column commerce.shipment.awb_normalized is 'commerce.fn_normalize_awb(awb), unique per entity; open-item key SHIPMENT:{awb_normalized}.';
comment on column commerce.shipment.kind is 'FORWARD, EXCHANGE, RETURN_PICKUP or CASH_COLLECTION (the courier feed is authoritative).';
comment on column commerce.shipment.status is 'Physical status: CREATED, IN_TRANSIT, OUT_FOR_DELIVERY, DELIVERED, PARTIALLY_DELIVERED, RETURNED, LOST, CANCELLED.';
comment on column commerce.shipment.provider_party_id is 'Party that settles the COD (courier or aggregator); set by the first courier event at the latest.';
comment on column commerce.shipment.carrier_party_id is 'Party that carries the parcel (the provider itself unless the provider is an aggregator).';
comment on column commerce.shipment.related_shipment_id is 'For EXCHANGE and RETURN_PICKUP: the forward shipment the service relates to.';
comment on column commerce.shipment.related_awb is 'relatedAwb as reported by the courier (resolved into related_shipment_id when known).';
comment on column commerce.shipment.currency is 'Currency of every amount of the shipment (the order currency).';
comment on column commerce.shipment.initial_cod_minor is 'COD to collect when the parcel was handed over (negative for a RETURN_PICKUP refund).';
comment on column commerce.shipment.cod_history is 'COD changes as a JSON array (shape in the migration header); exposed by v_cod_change.';
comment on column commerce.shipment.status_history is 'Courier status events as a JSON array, including late events that were not applied.';
comment on column commerce.shipment.final_cod_minor is 'COD the courier reported as collected at the final event (collectedCodMinor).';
comment on column commerce.shipment.cod_due_minor is 'What the courier owes for the shipment per commerce (expected COD less refused lines, or the refusal fee); set at the final event.';
comment on column commerce.shipment.refusal_fee_minor is 'Refusal fee the courier collected from the customer at a refused delivery.';
comment on column commerce.shipment.return_reason is 'Reason of a RETURNED parcel: REFUSED, UNREACHABLE, ...';
comment on column commerce.shipment.declared_weight_grams is 'Weight declared to the courier in grams (fee audit weight band).';
comment on column commerce.shipment.governorate is 'Destination governorate.';
comment on column commerce.shipment.city is 'Destination city.';
comment on column commerce.shipment.zone is 'Courier zone of the destination (fee audit).';
comment on column commerce.shipment.last_sequence is 'Highest courier sequence applied to the state: the source-ordering guard.';
comment on column commerce.shipment.ofd_sequence is 'Sequence of the OUT_FOR_DELIVERY event; COD changes up to it are before out-for-delivery.';
comment on column commerce.shipment.final_sequence is 'Sequence of the final event (DELIVERED, PARTIALLY_DELIVERED or RETURNED).';
comment on column commerce.shipment.picked_up_on is 'Date of the first IN_TRANSIT event (entity time zone).';
comment on column commerce.shipment.out_for_delivery_on is 'Date of the OUT_FOR_DELIVERY event.';
comment on column commerce.shipment.delivered_on is 'Date of the DELIVERED or PARTIALLY_DELIVERED event (service completed for EXCHANGE, RETURN_PICKUP, CASH_COLLECTION).';
comment on column commerce.shipment.returned_on is 'Date of the RETURNED event.';
comment on column commerce.shipment.lost_on is 'Date of the LOST event.';
comment on column commerce.shipment.last_event_at is 'Source time of the last applied courier event.';
comment on column commerce.shipment.last_event_on is 'Date of last_event_at in the entity time zone (lost-parcel detection).';
comment on column commerce.shipment.reference_only is 'Copied from the order: before cut-over, never posts.';
comment on column commerce.shipment.last_inbox_id is 'webhook_inbox row of the last applied event (provenance; no foreign key).';
comment on column commerce.shipment.version is 'Optimistic concurrency counter, bumped on every update.';
comment on column commerce.shipment.created_at is 'Wall-clock creation time (application supplied).';
comment on column commerce.shipment.updated_at is 'Wall-clock time of the last update (application supplied).';

-- Per-line quantities and amounts of a shipment (SPEC 5.3: "a child table counted in sales_order_line"). OUT lines go
-- to the customer (FORWARD lines, an exchange's replacement), BACK lines come back (an exchange's returned item, a
-- return pickup). The delivered_* amounts are frozen at the final event and are what the business event posts.
create table commerce.shipment_line (
    id                    uuid        primary key,
    tenant_id             uuid        not null references tenant (id) on delete cascade,
    entity_id             uuid        not null references legal_entity (id),
    shipment_id           uuid        not null,
    line_no               int         not null check (line_no >= 1),
    direction             text        not null check (direction in ('OUT', 'BACK')),
    order_line_id         uuid        null,
    product_id            uuid        null references commerce.product (id),
    sku                   text        not null check (length(sku) between 1 and 64),
    qty                   int         not null check (qty > 0),
    delivered_qty         int         null,
    gross_minor           bigint      not null check (gross_minor >= 0),
    concession_minor      bigint      not null default 0,
    delivered_gross_minor bigint      null check (delivered_gross_minor >= 0),
    delivered_vat_minor   bigint      null check (delivered_vat_minor >= 0),
    delivered_net_minor   bigint      null check (delivered_net_minor >= 0),
    tax_code              text        null,
    vat_rate_bp           int         null check (vat_rate_bp between 0 and 10000),
    unit_cost_minor       bigint      null check (unit_cost_minor >= 0),
    cost_minor            bigint      null check (cost_minor >= 0),
    created_at            timestamptz not null,
    updated_at            timestamptz not null,
    unique (shipment_id, line_no),
    foreign key (shipment_id, entity_id) references commerce.shipment (id, entity_id),
    foreign key (order_line_id, entity_id) references commerce.sales_order_line (id, entity_id),
    check (delivered_qty between 0 and qty),
    check (gross_minor - concession_minor >= 0),
    check ((delivered_qty is null) = (delivered_gross_minor is null)),
    check ((delivered_gross_minor is null) = (delivered_vat_minor is null)),
    check ((delivered_gross_minor is null) = (delivered_net_minor is null)),
    check (delivered_net_minor is null or delivered_net_minor = delivered_gross_minor - delivered_vat_minor)
);
create index shipment_line_order_line_idx on commerce.shipment_line (order_line_id) where order_line_id is not null;
select platform_enable_rls('commerce.shipment_line');
select platform_enable_entity_rls('commerce.shipment_line');

comment on table commerce.shipment_line is
    'Lines of a shipment with delivered quantities and the amounts frozen at the final event.';
comment on column commerce.shipment_line.id is 'Shipment line id (UUIDv7).';
comment on column commerce.shipment_line.tenant_id is 'Owning tenant (RLS).';
comment on column commerce.shipment_line.entity_id is 'Legal entity of the shipment (composite foreign key).';
comment on column commerce.shipment_line.shipment_id is 'The shipment.';
comment on column commerce.shipment_line.line_no is 'Line position within the shipment, 1-based.';
comment on column commerce.shipment_line.direction is 'OUT = goods to the customer, BACK = goods returning from the customer.';
comment on column commerce.shipment_line.order_line_id is 'Order line shipped or returned (null for an exchange replacement SKU that is not on the order).';
comment on column commerce.shipment_line.product_id is 'Catalog product of the SKU.';
comment on column commerce.shipment_line.sku is 'SKU (canonical upper case).';
comment on column commerce.shipment_line.qty is 'Quantity handed to the courier (OUT) or to be collected (BACK).';
comment on column commerce.shipment_line.delivered_qty is 'Quantity delivered (OUT) or collected (BACK) at the final event; 0 for refused lines; null before.';
comment on column commerce.shipment_line.gross_minor is 'VAT-inclusive value of qty as sold (order line pro rata), before any COD concession.';
comment on column commerce.shipment_line.concession_minor is 'Share of a COD change before out-for-delivery allocated to the line (largest remainder); negative for an uplift.';
comment on column commerce.shipment_line.delivered_gross_minor is 'VAT-inclusive value of delivered_qty after the concession (what posts).';
comment on column commerce.shipment_line.delivered_vat_minor is 'VAT contained in delivered_gross_minor.';
comment on column commerce.shipment_line.delivered_net_minor is 'delivered_gross_minor - delivered_vat_minor.';
comment on column commerce.shipment_line.tax_code is 'Tax code of the line (from the order line, or the product for a replacement).';
comment on column commerce.shipment_line.vat_rate_bp is 'VAT rate in basis points.';
comment on column commerce.shipment_line.unit_cost_minor is 'Standard unit cost effective on the final event date (frozen then).';
comment on column commerce.shipment_line.cost_minor is 'unit_cost_minor * delivered_qty: COGS of the line.';
comment on column commerce.shipment_line.created_at is 'Wall-clock creation time (application supplied).';
comment on column commerce.shipment_line.updated_at is 'Wall-clock time of the last update (application supplied).';

-- 6. Grants beyond the schema defaults (select, insert, update) ---------------------------------------------------------
revoke update on commerce.product_cost from mizan_app;      -- append-only: corrections are new revisions
grant delete on commerce.sales_order_line to mizan_app;     -- orders/updated replaces the lines before the first shipment
