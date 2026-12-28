# Commerce sync (module `commerce`, schema `commerce`): internal design

Lane B, R1. The contracts phase delivered the schema, the SQL contract, the public Java API, the REST surface (bodies
answer 501) and this design. The build phase implements it as written here. When this file and `docs/SPEC.md`
disagree, SPEC wins: report the conflict, do not code around it silently.

Sources:
- `docs/SPEC.md`: 4.1 (module rules), 4.3 (events), 4.4 (views), 5.3 (commerce), 8 (tests).
- `docs/PRODUCT.md`: module 3, the shipment money state machine, webhook handling (6), field encryption (8.9), R1 tour
  step 4.
- `docs/spec/generator.md`: 5 (webhook bodies, backfill) and 6-7 (world facts, planted cases).
- `docs/spec/platform.md`: tenancy, clone steps, webhooks SPI, jobs, audit.

## 1. Summary

Commerce mirrors two sources into an order-level subledger:
- the store, through the `SHOPIFY_MOCK` connector: orders and fulfillments;
- the couriers, through the `COURIER_FEED_MOCK` connector: shipment statuses and COD changes.

It keeps:
- one `sales_order` per store order, with its `sales_order_line`s;
- one `shipment` per AWB. Each shipment keeps its COD history and courier timeline as JSON arrays and has
  `shipment_line`s that record the delivered quantity of each line.

When a shipment reaches its final state, commerce computes the amounts that state implies:
- concessions agreed before out-for-delivery;
- refused lines;
- the deposit and the shipping charge;
- standard costs.

It then submits exactly one business event (SPEC 4.3) to the ledger, in the same transaction.

Commerce stores no money state. `commerce.v_shipment.money_state` projects it from three inputs: the physical status,
the shipment's Cash-at-courier open item and its exceptions.

## 2. Files (lane-owned paths)

| Path | Content |
|---|---|
| `backend/src/main/resources/db/migration/V30__commerce_tables.sql` | schema, grants, `commerce.fn_normalize_awb`, the 6 tables, RLS, indexes, column comments |
| `backend/src/main/resources/db/migration/V31__commerce_views.sql` | the 7 views (SQL contract), view grants |
| `backend/src/main/resources/db/migration/V32__commerce_clone_steps.sql` | 6 clone functions, registered at ordinals 3000-3050 |
| `backend/src/main/java/app/mizan/commerce/*` | public API (section 5) |
| `backend/src/main/java/app/mizan/commerce/web/*` | 3 controllers, DTO records (section 11) |
| `backend/src/test/java/app/mizan/commerce/*` | `AwbTest`, `CommerceEventsTest` (unit), `CommerceContractIT` |

Build phase:
- Internal packages: `app.mizan.commerce.orders`, `.shipments`, `.webhooks`, `.journey`, `.catalog`, `.pii` and
  `.backfill`. Spring Modulith keeps them private.
- Migrations: `V33`-`V39` (`V30`-`V32` are frozen once copied back).
- Resources: `backend/src/main/resources/commerce/`.
- Web: `web/src/features/commerce`.

## 3. Tables

Rules for every table:
- `tenant_id` is required, with forced tenant RLS.
- Entity-owned tables also have `entity_id`, with the restrictive entity policy. Child rows repeat the parent's
  `entity_id`, enforced by composite foreign keys `(id, entity_id)`, so a child can never sit in another entity than
  its parent.
- Money is `bigint` minor units plus `currency`.
- `created_at` and `updated_at` have no default. Java supplies them from `AppClock.instant()`, so the migration
  contains no `now()` (ADR-006 / `SqlContractTest`).
- Ids are UUIDv7 (`Ids.newId()`).
- Every update bumps `version`.

### 3.1 `commerce.product` (tenant-wide)

- `sku`: canonical upper case, unique per tenant.
- Descriptive columns: `name_en`, `name_ar`, `category` (`[A-Z][A-Z0-9_]*`), `grams`, `tax_code`.
- `list_price_minor` and `currency` are set together or both null (informational shelf price).
- `active`.
- `source`: SEED, IMPORT, WEBHOOK or MANUAL. WEBHOOK means the product was auto-created from an unknown SKU on an
  order.

Decision D1: products are tenant-wide (one SKU master for every entity) and costs are per entity, because they are in
the entity's functional currency.

### 3.2 `commerce.product_cost` (entity-owned, append-only)

- Columns: `product_id`, `effective_from`, `revision` (>= 1), `unit_cost_minor` (>= 0), `currency`,
  `source` (SEED, IMPORT, MANUAL or GO_LIVE), `source_ref`, `note`, `created_by`.
- Unique key: `(tenant_id, entity_id, product_id, effective_from, revision)`.
- `mizan_app` has no UPDATE on this table. A correction is the next revision for the same date, and the highest
  revision wins.
- `v_product_cost` derives `effective_to` (inclusive; null while current).

### 3.3 `commerce.sales_order` (entity-owned)

| Column | Rule |
|---|---|
| `connector_id` | store connector (null for BACKFILL and SEED rows) |
| `source` | WEBHOOK, BACKFILL or SEED |
| `channel` | `SHOPIFY` in R1 (profitability rolls up by it) |
| `external_id` | Shopify `id` as text. Unique `(tenant, entity, channel, external_id)` |
| `order_number` | Shopify `name` without `#` (`SB7510`). Unique `(tenant, entity, channel, order_number)` |
| `order_number_normalized` | generated: `commerce.fn_normalize_awb(order_number)`; never null |
| `ordered_at` / `ordered_on` | `created_at`; `ordered_on` is that instant's date in the entity's time zone |
| `payment_method` | `COD` when `payment_gateway_names` contains a gateway matching `/cash on delivery\|cod/i`, else `PREPAID` |
| `status` | order status projection (6.2) |
| `reference_only` | `ordered_on < legal_entity.cut_over_date` (false while the cut-over date is null); set at insert (edge case 13.9) |
| `subtotal_minor` | `subtotal_price` (lines after discounts, VAT included) |
| `discount_minor` | `total_discounts`, informational |
| `shipping_gross_minor`, `shipping_vat_minor`, `shipping_tax_code` | from `shipping_lines` and their `tax_lines` |
| `tax_minor` | `total_tax` |
| `total_minor` | `total_price`. CHECK `total = subtotal + shipping_gross` |
| `customer_external_id`, `customer_label` | store customer id; masked label (10.3) |
| `customer_name_enc`, `customer_phone_enc`, `pii_key_id`, `customer_name_bidx`, `customer_phone_bidx` | section 10. CHECK: ciphertext requires a key id; each bidx is 32 bytes |
| `ship_governorate`, `ship_city` | `shipping_address.province` and `city` |
| `tags` | `tags` split on `,`, trimmed |
| `note` | as received |
| `cancelled_at`, `cancel_reason` | set exactly when `status = CANCELLED` (CHECK) |
| `source_updated_at` | Shopify `updated_at` of the last applied order event: the source-ordering guard (8.2) |
| `last_inbox_id` | provenance, no foreign key (inbox rows may be purged) |

The customer's email and street address are not stored (data minimisation; finance does not need them).

### 3.4 `commerce.sales_order_line` (entity-owned)

Columns:
- `line_no` (1-based, store order) and `external_id` (Shopify line item id; unique per order when present);
- `product_id` (resolved by SKU, auto-creating a WEBHOOK product if unknown), `sku`, `title`, `qty`;
- `unit_price_minor` (Shopify `price`) and `discount_minor` (the sum of `discount_allocations[].amount`; when there
  are none, `total_discount`);
- `gross_minor`, with CHECK `= unit_price_minor*qty - discount_minor`;
- `vat_minor` (the sum of `tax_lines[].price`) and `net_minor`, with CHECK `= gross - vat`;
- `tax_code`, `vat_rate_bp` (7.2) and `grams`.

The lines are replaced (DELETE plus INSERT) only by a store edit before the order has any shipment. This is the only
DELETE grant in the schema. Shipped, delivered and returned quantities are not stored here: `v_order_line` sums them
from `shipment_line`.

### 3.5 `commerce.shipment` (entity-owned, one row per AWB)

| Column | Rule |
|---|---|
| `order_id` | the order (exchanges and return pickups belong to the original order). Composite FK with `entity_id` |
| `connector_id` | courier connector of the last applied courier event |
| `awb`, `awb_normalized` | as received; generated `fn_normalize_awb(awb)`, unique `(tenant, entity, awb_normalized)` |
| `kind` | FORWARD, EXCHANGE, RETURN_PICKUP or CASH_COLLECTION; the courier feed is authoritative (8.3) |
| `status` | physical status (6.1) |
| `provider_party_id`, `carrier_party_id` | party (PROVIDER) by code; required once the status is past CREATED (CHECK) |
| `related_shipment_id`, `related_awb` | for EXCHANGE and RETURN_PICKUP: the forward shipment (`relatedAwb`) |
| `currency` | the order currency |
| `initial_cod_minor` | COD at hand-over (8.3); negative for a RETURN_PICKUP; required past CREATED (CHECK) |
| `cod_history` | JSON array, see below; exposed by `v_cod_change` |
| `status_history` | JSON array, see below |
| `final_cod_minor` | `collectedCodMinor` of the final event |
| `cod_due_minor` | what the courier owes per commerce (7.8); set at the final event, only in a final status (CHECK) |
| `refusal_fee_minor`, `return_reason` | from the final event |
| `declared_weight_grams`, `governorate`, `city`, `zone` | latest values from the courier feed |
| `last_sequence` | highest applied courier `sequence`: the source-ordering guard |
| `ofd_sequence` | sequence of the latest OUT_FOR_DELIVERY event at or below the final event |
| `final_sequence` | sequence of the applied final event |
| `picked_up_on`, `out_for_delivery_on`, `delivered_on`, `returned_on`, `lost_on` | event dates in the entity time zone (CHECKs tie them to the status) |
| `last_event_at`, `last_event_on` | source time and date of the last applied event (lost-parcel detection) |
| `reference_only` | copied from the order at insert |

Shape of each `cod_history` entry (ordered by `seq`, unique `seq`):
`{"seq", "source", "oldMinor", "newMinor", "changedAt", "reason", "providerEventId"}`.
- `source` is `COURIER_DASHBOARD` (or the feed's own source) for a `shipments/cod_changed` event.
- `source` is `STATUS_EVENT` for an entry derived from a status event's `codAmountMinor` (7.3).

Shape of each `status_history` entry (ordered by `seq`, unique `seq`):
`{"seq", "status", "occurredAt", "codAmountMinor", "providerEventId", "applied"}`. `applied = false` marks a late or
contradicting event, kept for the record.

Decision D2: the COD history is a JSON array on the shipment, as SPEC 5.3 says. The courier timeline is a second array,
`status_history`. The money journey shows it, and it makes out-of-order folding deterministic.

### 3.6 `commerce.shipment_line` (entity-owned)

Columns:
- `line_no` and `direction`. `OUT` means goods to the customer: FORWARD lines and an exchange's replacement. `BACK`
  means goods collected back: an exchange's original and a return pickup's items.
- `order_line_id`, null for a replacement SKU that is not on the order. Composite FK with `entity_id`.
- `product_id`, `sku`, `qty`.
- `delivered_qty`, null before the final event. 0..qty: refused = 0; BACK = quantity collected.
- `gross_minor`: value of `qty` as sold, before any concession (7.5).
- `concession_minor`: the line's share of a COD change before out-for-delivery (7.4), negative for an uplift.
- `delivered_gross_minor`, `delivered_vat_minor`, `delivered_net_minor`: frozen at the final event. These are what
  posts.
- `tax_code`, `vat_rate_bp`, `unit_cost_minor` (frozen at the final event) and `cost_minor`.

CHECKs: `delivered_qty`, `delivered_gross_minor`, `delivered_vat_minor` and `delivered_net_minor` are null together;
net = gross - VAT; `gross - concession >= 0`.

Decision D3: per-line delivered quantities live in the child table `shipment_line`, one of the two options SPEC 5.3
allows. In the PRODUCT 10.x table budget it counts under `sales_order_line`. It has a view of its own and integrity a
JSON column cannot give.

### 3.7 Grants and RLS

- `grant usage on schema commerce to mizan_app`.
- Default privileges in `commerce`: SELECT, INSERT and UPDATE on tables. There is no DELETE by default; new commerce
  tables inherit this.
- `product_cost`: UPDATE revoked (append-only).
- `sales_order_line`: DELETE granted (store edits).
- Views: INSERT and UPDATE revoked. They are read-only even though simple views are auto-updatable.
- Tenant RLS on all 6 tables; the entity policy on the 5 entity-owned tables (all except `product`).
- `CommerceContractIT` asserts every one of these grants and policies.

### 3.8 Clone steps (V32)

| Ordinal | Function | Remapped |
|---|---|---|
| 3000 | `clone_commerce_product` | id |
| 3010 | `clone_commerce_product_cost` | id, entity_id, product_id, created_by |
| 3020 | `clone_commerce_sales_order` | id, entity_id, connector_id, last_inbox_id |
| 3030 | `clone_commerce_sales_order_line` | id, entity_id, order_id, product_id |
| 3040 | `clone_commerce_shipment` | id, entity_id, order_id, connector_id, provider/carrier party, related_shipment_id, last_inbox_id |
| 3050 | `clone_commerce_shipment_line` | id, entity_id, shipment_id, order_line_id, product_id |

- Every function lives in `public`, has `set search_path = public, pg_temp`, and has EXECUTE revoked from PUBLIC.
- The JSON histories carry provider event ids, not row ids, and are copied unchanged.
- Generated columns recompute.
- Ciphertexts and blind indexes are copied as they are. This is valid because the GCM AAD and the HMAC key do not
  depend on row ids or tenants (10.1).
- `platform_delete_tenant` removes a sandbox's commerce rows through `on delete cascade` from `tenant`. The NO ACTION
  foreign keys between commerce tables are checked at the end of the statement; the contract IT proves it.

Business event keys embed the shipment id (`OrderDelivered:{shipmentId}`). Commerce stores no key: `v_shipment`
derives it from the (remapped) id. The ledger's clone of `business_event` must rewrite the id inside the key
(section 17).

## 4. SQL contract

### 4.1 Views (all `security_invoker = true`)

In each view, the SPEC 4.4 columns come right after `tenant_id, entity_id`, in SPEC order. Additions follow; they are
appended in later releases, never renamed or dropped.

| View | SPEC columns | Additions |
|---|---|---|
| `v_order` | `id, order_number, external_id, channel, ordered_at, payment_method, currency, total_minor, status, reference_only` | `order_number_normalized, ordered_on, source, connector_id, subtotal_minor, discount_minor, shipping_gross_minor, shipping_vat_minor, tax_minor, customer_label, governorate, city, cancelled_at, cancel_reason, created_at, updated_at` (no PII ciphertext or bidx) |
| `v_shipment` | `id, order_id, order_number, awb, awb_normalized, provider_party_id, carrier_party_id, kind, status, money_state, expected_cod_minor, final_cod_minor, declared_weight_grams, zone, picked_up_on, out_for_delivery_on, delivered_on, returned_on, reference_only, currency` | `open_item_key` (`SHIPMENT:` + awb_normalized), `order_external_id, order_number_normalized, provider_code, carrier_code, initial_cod_minor, cod_due_minor, refusal_fee_minor, return_reason, related_shipment_id, related_awb, governorate, city, lost_on, last_event_at, last_event_on, last_sequence, ofd_sequence, final_sequence, business_event_type, business_event_key, connector_id, created_at, updated_at` |
| `v_shipment_line` | `shipment_id, order_line_id, sku, qty, delivered_qty, gross_minor, unit_cost_minor` | `id, line_no, direction, product_id, concession_minor, delivered_gross_minor, delivered_net_minor, delivered_vat_minor, tax_code, vat_rate_bp, cost_minor, currency` |
| `v_cod_change` | `shipment_id, seq, source, old_minor, new_minor, changed_at, before_out_for_delivery` | `awb, awb_normalized, currency, reason, provider_event_id` |
| `v_order_line` (extra) | | `id, order_id, line_no, external_id, product_id, sku, title, qty, unit_price_minor, discount_minor, gross_minor, net_minor, vat_minor, tax_code, vat_rate_bp, currency, shipped_qty, delivered_qty, returned_qty` |
| `v_product` (extra, tenant-wide) | | `id, sku, name_en, name_ar, category, grams, tax_code, list_price_minor, currency, active, source, created_at, updated_at` |
| `v_product_cost` (extra) | | `id, product_id, sku, effective_from, effective_to, revision, unit_cost_minor, currency, source, source_ref, created_at` |

Semantics other modules rely on:

- **`expected_cod_minor`** is the `newMinor` of the last `cod_history` entry that is "before out-for-delivery";
  without such an entry it is `initial_cod_minor`. An entry counts as before out-for-delivery when:
  - `seq <= ofd_sequence`, when an OUT_FOR_DELIVERY event is known;
  - otherwise `seq < final_sequence`, when the final event is known;
  - otherwise always (provisional while the parcel has not gone out).

  The boundary includes the OFD sequence itself, so a COD shown on the OFD event (a `STATUS_EVENT` entry at that
  sequence) counts. An explicit `cod_changed` event never shares a sequence with a status event.
- **`v_cod_change.before_out_for_delivery`** uses the same rule. Settlement's SHORT_COLLECTION check
  (SPEC 5.5) may use only changes with `true` to explain a lower collection.
- **`cod_due_minor`** is what the courier owes for the shipment per commerce (7.8). Settlement compares the statement's
  collected COD with it.
- **`business_event_type`** and **`business_event_key`** name the event of the shipment's current final state.
  `CommerceEvents.eventTypeFor` is the Java twin. Join to `ledger.v_business_event.event_key` to tell whether it posted.
  This powers an invariant: a final, non-reference shipment whose event is missing or FAILED.
- **`open_item_key`** is the key of the shipment's Cash-at-courier item in `ledger.v_open_item`.

### 4.2 `commerce.fn_normalize_awb(text) returns text`

The definition is `IMMUTABLE STRICT PARALLEL SAFE`, SECURITY INVOKER, and executable by everyone:
- apply NFKC;
- translate Arabic-Indic and extended Arabic-Indic digits to ASCII;
- remove everything except `[0-9A-Za-z]`;
- convert to upper case;
- return null for an empty result.

`app.mizan.commerce.Awb.normalize` is the Java twin; `CommerceContractIT` compares the two on 11 samples. Both
generated columns use it.

Use the same rule for every AWB and order reference. Intake, settlement and banking cannot depend on commerce Java, so
they call the SQL function from their SQL, or the shared platform helper requested in section 17.

### 4.3 `money_state` now and later; migration ordering

V31 defines `money_state` from the physical status only. This is the contract placeholder:
- CREATED becomes AWAITING_PICKUP;
- OUT_FOR_DELIVERY becomes IN_TRANSIT;
- every other status keeps its own name.

The final projection (6.3) reads the ledger, settlement, intake and disputes views. Flyway applies migrations in
version order on a fresh database: ledger `V1x` runs before commerce `V3x`, but intake `V4x`, settlement `V5x` and
disputes `V7x` run after it. So a `V3x` view cannot reference `disputes.v_exception`.

Plan (decision D4):
1. Build-phase migration `V33__commerce_money_state.sql`: `create or replace view commerce.v_shipment` with the same
   columns in the same order. The money state uses the status plus the ledger inputs (open item, the journal that
   credited it, the REMIT item). Ledger views exist by V33.
2. The exception-driven states (OVERDUE, CLAIMED, RECOVERED, WRITTEN_OFF, EXPIRED, LOST via LOST_PARCEL) need
   `disputes.v_exception`. They go into a repeatable migration `R__commerce_money_state.sql`, which Flyway runs after
   every versioned migration and re-runs when its checksum changes. It contains the full expression of 6.3. This needs
   the integrator's approval because lanes.md lists only V-ranges (section 17).
3. Fallback if `R__` is refused: the column becomes `commerce.fn_money_state(shipment_id)`, a plpgsql STABLE SECURITY
   INVOKER function. plpgsql binds relations at execution, not at creation. It is slower (one call per row) but
   acceptable at R1 volumes (about 1,000 shipments per entity).

## 5. Public Java API (`app.mizan.commerce`)

| Type | Purpose |
|---|---|
| `ShipmentKind`, `ShipmentStatus` (`isFinal`, `isTerminal`), `MoneyState`, `OrderStatus`, `PaymentMethod` | enums of the SQL contract (the view values) |
| `Awb` | `normalize`, `openItemKey`, `OPEN_ITEM_PREFIX` |
| `CommerceEvents` | event types, `key(type, shipmentId)`, `eventTypeFor(kind, status, refusalFee, referenceOnly)`, `SOURCE_MODULE`, `SOURCE_TYPE_SHIPMENT` |
| `CommerceEvent` (sealed) | `OrderDelivered`, `PartialDelivery`, `RefusalFeeCollected`, `ExchangeDelivered`, `ReturnPickupRefundPaidByCourier`, `CashCollected`; line record `DeliveredLine` |
| `ProductCatalog` + `ProductUpsert`, `ProductCostEntry`, `ProductCostSource` | catalog and cost writes (seed builder, SKU cost import) |
| `ReferenceOrderBackfill` + `BackfillRecord`, `BackfillResult` | the cut-over backfill (section 9) |

Event payloads (SPEC 4.3 members first, additions marked +):

| Record | Members |
|---|---|
| `OrderDelivered` / `PartialDelivery` | `shipmentId, awb, orderId, orderNumber, providerPartyId, deliveredOn, codFinalMinor, lines[DeliveredLine], shippingGrossMinor, shippingNetMinor, shippingVatMinor`, + `currency, depositAppliedMinor, shippingTaxCode` |
| `RefusalFeeCollected` | `shipmentId, awb, providerPartyId, collectedOn, feeGrossMinor, feeNetMinor, feeVatMinor`, + `currency, taxCode, orderId` |
| `ExchangeDelivered` | `shipmentId, awb, providerPartyId, deliveredOn, codNetMinor, returnedLines, newLines`, + `currency, orderId, relatedShipmentId` |
| `ReturnPickupRefundPaidByCourier` | `shipmentId, awb, providerPartyId, pickedUpOn, refundGrossMinor, lines`, + `currency, orderId, relatedShipmentId` |
| `CashCollected` | `shipmentId, awb, orderId, collectedOn, amountMinor`, + `currency, providerPartyId` |
| `DeliveredLine` | `orderLineId, sku, qty, deliveredQty, grossMinor, netMinor, vatMinor, taxCode, costMinor` |

Guarantees enforced by the compact constructors (`CommerceEventsTest`):
- `awb` is normalised.
- Every gross equals net plus VAT.
- A refused line carries no amounts.
- OrderDelivered: every line is fully delivered.
- PartialDelivery: at least one line has `deliveredQty < qty` and at least one has `deliveredQty > 0`.
- The balance identity holds:
  - delivery events: `codFinalMinor + depositAppliedMinor = sum(lines.gross) + shippingGrossMinor`;
  - exchange: `codNetMinor + sum(returned gross) = sum(new gross)` and `codNetMinor >= 0`;
  - return pickup: `refundGrossMinor = sum(lines.gross) > 0`;
  - cash collection and refusal fee amounts are positive.

So the posting rule can always post the payload. The records serialise to exactly their components:
`eventType()`, `eventKey()`, `documentDate()` and `openItemKey()` are not payload members.

Submitting an event (build phase):
`BusinessEvents.submit(new BusinessEventDraft(entityId, e.eventType(), e.eventKey(), e.documentDate(), "commerce", "shipment", e.shipmentId(), json.valueToTree(e)))`.
It runs in the transaction that applies the final status.

Commerce owns no SPEC 4.2 job type. Its only internal job is `commerce.sweep-shipments` (8.4).

## 6. State machines

### 6.1 Shipment physical status

States: `CREATED, IN_TRANSIT, OUT_FOR_DELIVERY, DELIVERED, PARTIALLY_DELIVERED, RETURNED, LOST, CANCELLED`.
- Final states: DELIVERED, PARTIALLY_DELIVERED, RETURNED.
- Terminal states: the final states plus LOST and CANCELLED.

Each courier event carries the full current status and a per-shipment `sequence` (shared with `cod_changed`). The
state is a fold over `status_history` in `seq` order: the event with the highest applied sequence wins. An arriving
event is first appended to `status_history`; a `seq` already present is a replay and does nothing.

The event is applied only when all of these hold:
- (a) `seq > last_sequence`;
- (b) the transition from the current status is in the table below;
- (c) the guards hold.

Otherwise it stays in `status_history` with `applied = false`:
- a late event (`seq <= last_sequence`): no audit, but it still fills a missing date (below);
- a contradiction: audit `commerce.shipment_event_rejected` with `{seq, status, reason}`.

| From | To (event with a higher sequence) | Guard / effect |
|---|---|---|
| (none) | any courier status | creates the shipment (8.3); then as from CREATED |
| CREATED | IN_TRANSIT, OUT_FOR_DELIVERY, DELIVERED, PARTIALLY_DELIVERED, RETURNED, LOST | provider, carrier and initial COD are set first; missing intermediate events are allowed |
| CREATED | CANCELLED | store `orders/cancelled` only, never the courier feed |
| IN_TRANSIT | IN_TRANSIT | repeat scan: updates `last_event_*`, zone and weight |
| IN_TRANSIT | OUT_FOR_DELIVERY | `ofd_sequence := seq`, `out_for_delivery_on` |
| IN_TRANSIT, OUT_FOR_DELIVERY | DELIVERED, PARTIALLY_DELIVERED, RETURNED, LOST | final handling (below) |
| OUT_FOR_DELIVERY | IN_TRANSIT | failed attempt, back to hub |
| OUT_FOR_DELIVERY | OUT_FOR_DELIVERY | re-attempt: `ofd_sequence := seq` (the latest attempt counts) |
| LOST | DELIVERED, PARTIALLY_DELIVERED, RETURNED | parcel found (LOST posts nothing, so nothing to undo) |
| DELIVERED, PARTIALLY_DELIVERED, RETURNED, CANCELLED | anything | rejected (contradiction); settlement's STATUS_CONFLICT covers a statement that disagrees |

Guards on final events:
- **PARTIALLY_DELIVERED** requires kind FORWARD. The quantities decide the status:
  - all `deliveredQuantity == quantity`: apply as DELIVERED;
  - all zero: apply as RETURNED;
  - mixed: PARTIALLY_DELIVERED.

  When the quantities overrule the label, audit `commerce.shipment_status_normalised` with the courier's label.
  PARTIALLY_DELIVERED for another kind is rejected.
- **DELIVERED (FORWARD)**: missing `deliveredQuantity` means the whole quantity. A quantity below `quantity` makes it
  PARTIALLY_DELIVERED, as above.
- **RETURN_PICKUP** ends DELIVERED (service done) with a negative `collectedCodMinor`. RETURNED means the pickup
  failed and nothing posts.
- **CASH_COLLECTION** ends DELIVERED (deposit collected); RETURNED means nothing was collected.

Dates are filled from their own events, whatever the arrival order. A late lower-sequence event fills a date that is
still null:
- the first IN_TRANSIT sets `picked_up_on`;
- the latest OFD at or below the final sequence sets `out_for_delivery_on` and `ofd_sequence`;
- the final event sets `delivered_on` or `returned_on`;
- LOST sets `lost_on`.

The applied event also updates `last_event_at`, `last_event_on` and the destination fields (governorate, city, zone,
declared weight).

Final handling (in the same transaction):
1. Set `final_sequence`, `final_cod_minor := collectedCodMinor`, `refusal_fee_minor`, `return_reason`.
2. Set the delivered quantities:
   - match `lines[]` by SKU to the OUT lines, in line order for repeated SKUs;
   - match `returnedLines[]` to the BACK lines;
   - for RETURNED, set every OUT line to `deliveredQty 0` and every BACK line to null.
3. Run the completeness check (8.4). When it passes, compute the amounts (section 7), freeze them on the lines and in
   `cod_due_minor`, and submit the event (7.9).
4. Update the order status (6.2).
5. Audit `commerce.shipment_status_changed` with `{from, to, seq, providerEventId}`.

### 6.2 Order status (stored projection)

Recomputed after every applied order or shipment event, under the order row lock. The first matching rule wins:
1. A store cancellation gives CANCELLED.
2. With no FORWARD shipment that is not CANCELLED, the status is OPEN.
3. Otherwise the non-cancelled FORWARD shipments decide:
   - any not terminal: SHIPPED;
   - all DELIVERED: DELIVERED;
   - all RETURNED: RETURNED;
   - all LOST: LOST;
   - any other mix of final states with at least one delivered unit: PARTIALLY_DELIVERED;
   - anything else (a mix of RETURNED and LOST): RETURNED.

Exchanges, return pickups and cash collections never change it. A status change is audited as
`commerce.order_status_changed` with `{from, to}`.

A cancellation after pickup keeps the order CANCELLED in the store's eyes, but the shipments continue (edge case
13.4).

### 6.3 Money-state projection (the final expression, to be built per 4.3)

Inputs for shipment `s`:
- `oi`: `ledger.v_open_item` where `item_key = s.open_item_key`, `account_system_key = 'CASH_AT_COURIER'` and
  `entity_id = s.entity_id` (0 or 1 row).
- `cleared_by`: the journals (`ledger.v_posting`) with a credit posting on `s.open_item_key` whose journal also has a
  posting on a `REMIT:%` key. Their REMIT items give `banked = every such REMIT item has closed_on is not null`.
- `ex`: the latest (`trigger_date desc, id desc`) row of `disputes.v_exception` where `shipment_id = s.id`, the type is
  in (DELIVERED_NOT_REMITTED, SHORT_COLLECTION, LOST_PARCEL, STATUS_CONFLICT) and the state is not DISMISSED.
- `settled_fees`: a row exists in `settlement.v_settlement_line` for the shipment with status MATCHED or POSTED.

Precedence, first match wins:

| # | Condition | money_state |
|---|---|---|
| 1 | `status = CANCELLED` | CANCELLED |
| 2 | `status = CREATED` | AWAITING_PICKUP |
| 3 | `ex.state = WRITTEN_OFF` | WRITTEN_OFF |
| 4 | `ex.state = RECOVERED` | RECOVERED |
| 5 | `ex.state = EXPIRED`, or `ex.state = WRITE_OFF_REQUESTED` reached from EXPIRED (SPEC 5.7: `EXPIRED -> WRITE_OFF_REQUESTED`; disputes exposes how, for example an `expired_on` date; until it does, `ex.claim_id is null` stands in) | EXPIRED |
| 6 | `ex.state in (IN_CLAIM, ACCEPTED, REJECTED, PARTIAL, WRITE_OFF_REQUESTED)` (the SPEC 5.7 exception states between a claim and its outcome) | CLAIMED |
| 7 | `status = LOST`, or `ex.type = LOST_PARCEL and ex.state = OPEN` | LOST |
| 8 | `ex.state = OPEN` and `ex.type in (DELIVERED_NOT_REMITTED, SHORT_COLLECTION, STATUS_CONFLICT)` | OVERDUE |
| 9 | `status in (IN_TRANSIT, OUT_FOR_DELIVERY)` | IN_TRANSIT |
| 10 | `status = RETURNED`, and either `oi` is open (refusal fee not yet remitted) or `not settled_fees` | RETURNED |
| 11 | `status = RETURNED` | CLOSED |
| 12 | `status in (DELIVERED, PARTIALLY_DELIVERED)` and `oi` is null and `reference_only` | CLOSED (settled before go-live: no item in the opening balances) |
| 13 | `status in (DELIVERED, PARTIALLY_DELIVERED)` and (`oi` is null or `oi.closed_on is null`) | the status (DELIVERED or PARTIALLY_DELIVERED); `oi` null = event not posted yet |
| 14 | `oi.closed_on is not null and banked` | BANKED |
| 15 | `oi.closed_on is not null` | REMITTED |

Rows 3-8 need disputes (the `R__` migration); rows 1-2 and 9-15 need only the ledger (V33). The PRODUCT guards map as
follows:
- OVERDUE is the disputes DELIVERED_NOT_REMITTED detector: the item is older than the provider's P90 lag plus grace,
  in business days. A short collection is shown as overdue too.
- REMITTED is the item netted to zero by a verified statement.
- BANKED is that statement's in-transit item cleared.
- EXPIRED is the claim window passing.

RETURN_PICKUP items are credit-side (negative balance) and follow the same rules. CASH_COLLECTION items follow the
FORWARD rules.

## 7. Algorithms

### 7.1 Money from the store

- Shopify amounts are decimal strings. Convert them with
  `Money.ofMajor(new BigDecimal(s), currency, RoundingMode.UNNECESSARY)`. More decimals than the currency allows is a
  parse error.
- Courier amounts are already minor units (`long`).
- The currency is `currency`; `presentment_currency` must be equal in R1, otherwise the event fails with
  `unsupported_presentment_currency`.

### 7.2 VAT and tax codes

- Line VAT is the store's `tax_lines[].price` sum (the source of truth); `vat_rate_bp = rate * 10000`.
- A recomputed VAT, needed after a concession or a partial quantity, is
  `HALF_UP(gross * rate_bp / (10000 + rate_bp))` (the generator uses the same formula). Net is gross minus VAT.
- Shipping VAT comes from `shipping_lines[].tax_lines`.
- Tax code: mapped from the entity's country pack and the rate.
  - Look it up in the tax module's code view if it exposes one (`tax.v_tax_code`, owner: ledger lane).
  - Otherwise use a constant R1 map in `commerce/tax-codes.json`: `{"EG": {"1400": "EG-VAT-14", "0": "EG-VAT-0"}}`.
  - An unmapped rate fails the event with `unmapped_tax_rate`; the job retries and the replay view shows it.

### 7.3 COD history and expected COD

`codInEffect(n)` is the `newMinor` of the last history entry with `seq < n`, else `initial_cod_minor`.

`initial_cod_minor` is set as follows:
- a FORWARD shipment created by a fulfillment: the order's COD due, which is
  `total_minor - deposits collected for the order` for COD orders and 0 for PREPAID;
- otherwise: the first courier event's `codAmountMinor`.

Explicit `cod_changed` events become entries with their own `seq` (a replayed `seq` is a no-op). Entries with source
`STATUS_EVENT` are derived data, rebuilt after every change to either history:
- walk the status events in `seq` order;
- when an event's `codAmountMinor` differs from `codInEffect(seq)`, computed over the explicit entries plus the
  derived entries before it, add a derived entry `{seq, STATUS_EVENT, old: codInEffect(seq), new: codAmountMinor}`.

The derivation is order-independent: a late `cod_changed` removes a derived entry it now explains. The expected COD is
the view rule of 4.1.

### 7.4 Concession allocation

For a FORWARD shipment at its final event:
- `baseline = sum(OUT gross) + shippingCarried - depositApplied` (7.6);
- `concession = baseline - expected_cod_minor`.

When `concession != 0`, split `|concession|` over the OUT lines by weights `gross_minor` with
`Allocation.largestRemainder`, then restore the sign. A COD raised before out-for-delivery gives a negative concession
(an uplift).

Guard: `|concession| <= sum(OUT gross)`. When it fails, posting is blocked (`commerce.posting_blocked` with reason
`concession_exceeds_lines`). The journey shows the event as NOT_SUBMITTED, and a person fixes the data. Shipping is
never reduced in R1.

For EXCHANGE, RETURN_PICKUP and CASH_COLLECTION the courier's COD defines the amounts (7.5), so there is no concession.

Example (`CommerceEventsTest`, `CommerceContractIT`): lines 249.00 and 2 x 239.00, shipping 50.00, total 777.00, COD
cut to 727.00 before OFD.
- The concession of 50.00 splits by gross 24,900 : 47,800 into 17.13 and 32.87.
- Delivered gross: 231.87 + 445.13 + shipping 50.00 = 727.00 = `codFinalMinor`.

### 7.5 Delivered amounts

OUT lines:
- `adjusted = gross - concession`;
- `delivered_gross = adjusted` when `deliveredQty == qty`, else `HALF_UP(adjusted * deliveredQty / qty)`;
- VAT is the order line's `vat_minor` pro rata when there is no concession and full delivery, otherwise recomputed
  (7.2).

Exchange (`EXCHANGE`):
- BACK lines (the original) take the forward shipment's delivered gross for that order line, pro rata by quantity,
  with its VAT and cost.
- OUT lines (the replacement) share `new_gross = expected_cod + sum(BACK gross)`. With several replacement lines the
  split uses `Allocation.largestRemainder` with the products' list prices as weights.
- `expected_cod < 0` blocks posting (`cheaper_exchange_is_a_refund`, R2 customer refunds).

Return pickup: BACK lines priced like an exchange's original. The guard `sum(BACK gross) = -expected_cod` must hold,
otherwise posting is blocked (`refund_differs_from_items`).

Cash collection: no lines; `amountMinor = expected_cod > 0`.

### 7.6 Shipping and deposits (once per order)

- The first FORWARD shipment of the order to reach DELIVERED or PARTIALLY_DELIVERED with a submitted event carries:
  - `shippingCarried = order.shipping_gross_minor`, with its VAT and tax code;
  - `depositApplied = sum(expected COD of the order's DELIVERED CASH_COLLECTION shipments)`.
- Later forward shipments carry 0 of both.
- The order row lock makes "first" race-free.
- A partial delivery charges the full shipping (generator: "the customer pays delivered lines + shipping").

### 7.7 Unit cost

- `unit_cost_minor` comes from `v_product_cost` for `(entity, product)` and the document date (the final event's
  date).
- `cost_minor = unit_cost * delivered_qty`.
- A missing cost posts 0 and is audited as `commerce.cost_missing` `{sku, on}`. Revenue and COD are never blocked by
  catalog data; profitability flags the order.

### 7.8 `cod_due_minor`

| Kind / final status | cod_due_minor |
|---|---|
| FORWARD DELIVERED | `expected_cod_minor` (= codFinal) |
| FORWARD PARTIALLY_DELIVERED | `sum(delivered_gross) + shippingCarried - depositApplied` (= codFinal) |
| any RETURNED | `refusal_fee_minor` (0 when none) |
| EXCHANGE, RETURN_PICKUP, CASH_COLLECTION DELIVERED | `expected_cod_minor` (negative for a return pickup) |

Reference-only shipments get it too: matching uses it, and it never posts.

### 7.9 Event selection and payload

`CommerceEvents.eventTypeFor(kind, status, refusalFee, referenceOnly)`:
- reference-only: none;
- RETURNED with a refusal fee greater than 0: RefusalFeeCollected;
- FORWARD DELIVERED: OrderDelivered;
- FORWARD PARTIALLY_DELIVERED: PartialDelivery;
- EXCHANGE DELIVERED: ExchangeDelivered;
- RETURN_PICKUP DELIVERED: ReturnPickupRefundPaidByCourier;
- CASH_COLLECTION DELIVERED: CashCollected;
- anything else: none.

Payload values:
- `codFinalMinor = cod_due_minor`. The courier owes the expected COD, not what it reports as collected, so a short
  collection (planted NE7204109141: 1,097 to 897 after OFD) stays open on the item and disputes claims it.
- Refusal fee: `feeGross = refusal_fee_minor`. VAT per 7.2 at the entity's standard rate; the code from the order's
  shipping tax code.
- The document date is the final event's date (`pickedUpOn` of a return pickup = its `delivered_on`).

Submission joins the transaction; the ledger's unique event key makes a replay a no-op. A record constructor rejecting
the payload is a programming or data error: it is audited as `commerce.posting_blocked` with the message, and the job
fails, so the replay view shows it.

### 7.10 Cursors

Both cursors are opaque base64url (no padding); a bad one is 400 `invalid_cursor`.

- Orders:
  - the cursor encodes `{orderedAt epoch micros}:{id}`;
  - query: `where (ordered_at, id) < (:at, :id) order by ordered_at desc, id desc limit :limit + 1`.
- Shipments:
  - the cursor encodes the last id (UUIDv7, so creation order);
  - query: `where id < :id order by id desc limit :limit + 1`.

The extra row decides `nextCursor`.

## 8. Webhook processing

### 8.1 Common pipeline (both processors)

- Platform job `platform.process-webhook {inboxId}` calls `WebhookProcessor.process(envelope)`. It runs bound to the
  tenant as SYSTEM with all entities, in one transaction with the inbox status change.
- Duplicate deliveries never reach commerce: `webhook_inbox` is unique on `provider_event_id`. A replay of the same
  inbox row must still be harmless: every step below is idempotent by `seq` or `updated_at`.
- **Entity**: an order's entity is `connector.config.entityId` when present and in scope, else the tenant's primary
  entity. A courier event's entity is that of the shipment's order.
- **Locks**: always lock the order row first (`select ... for update`), then the shipment row(s) in `awb_normalized`
  order. A courier event resolves its order without a lock first. One order's events then serialise, and no two
  processors can deadlock.
- **Inserts race-free**: `insert ... on conflict do nothing` on the natural key, then `select ... for update`.
- **Errors**:
  - A missing upstream row (a fulfillment or courier event for an order not received yet) throws
    `CommerceRetryLater`, so the job backs off (8 attempts).
  - An unknown party code, an unmapped tax rate or a malformed body throws `CommerceRejected` (`422` semantics). The
    job ends DEAD and the inbox row FAILED, which surfaces in the platform replay view; fixing the data and replaying
    re-runs the same code.
- **Audit**: `recordForEntity(entityId, action, "order" | "shipment", id, summary, data)`. The data includes
  `providerEventId` and `inboxId`.

### 8.2 `SHOPIFY_MOCK` (`orders/create`, `orders/updated`, `orders/cancelled`, `fulfillments/create`)

Order topics share create-or-update semantics: any order topic can create the order, because they may arrive out of
order.
1. Parse with 7.1 and 7.2:
   - `external_id = body.id`;
   - `order_number = name` without `#`;
   - `ordered_on` from `created_at` in the entity's zone;
   - `reference_only` from the cut-over date.
2. Lock the order by `(entity, SHOPIFY, external_id)`. When it is absent, insert it and its lines (products resolved
   or auto-created). Audit `commerce.order_received`.
3. Source-ordering guard: apply when
   - `body.updated_at > source_updated_at`, or
   - `body.updated_at = source_updated_at`, the topic is `orders/cancelled` and the order is not CANCELLED.

   Otherwise the event is stale and does nothing.
4. `orders/updated`:
   - with no shipment yet: replace the header amounts and the lines (DELETE plus INSERT), audit
     `commerce.order_updated`;
   - with a shipment: update only `tags`, `note` and `source_updated_at`; audit `commerce.order_edit_ignored`.
5. `orders/cancelled`:
   - set CANCELLED, `cancelled_at` and `cancel_reason`;
   - every CREATED shipment of the order becomes CANCELLED;
   - shipments already with the courier continue, audited as `commerce.order_cancelled_after_pickup`.
6. PII: encrypt the name and phone, compute the blind indexes and the label (section 10).

`fulfillments/create`:
1. Find the order by `order_id`; absent means `CommerceRetryLater`.
2. Upsert the shipment by `awb_normalized(tracking_number)`.
3. When new, insert it as CREATED with:
   - the kind inferred: a `.1` name suffix is FORWARD; otherwise EXCHANGE when `line_items` is non-empty, else
     RETURN_PICKUP;
   - `related_shipment_id` set to the order's latest FORWARD shipment for EXCHANGE and RETURN_PICKUP;
   - `provider_party_id` from `tracking_company`:
     - first `connector.config.trackingCompanies` (`{"Swift Courier": "SWIFT", ...}`);
     - else the PROVIDER party whose `name_en` without a trailing parenthesis matches case-insensitively;
     - else null until the courier feed.
4. Lines:
   - OUT lines from `line_items`, matched to order lines by `id`, else by SKU;
   - `gross = order line gross * qty / order qty`, HALF_UP;
   - an exchange replacement has `order_line_id` null and gross 0 until 7.5;
   - BACK lines are added by the first courier event (`returnedLines`).
5. When the shipment already exists (the courier feed came first), only fill what is missing: lines, `connector_id`.
6. Audit `commerce.shipment_created` (when new).

### 8.3 `COURIER_FEED_MOCK` (`shipments/status`, `shipments/cod_changed`)

`shipments/status`:
1. Resolve the shipment by `awb_normalized(awb)`.
2. When absent, resolve the order by `order.id` (absent means `CommerceRetryLater`). Then create the shipment from the
   body:
   - kind, provider and carrier codes;
   - OUT lines from `lines[]` and BACK lines from `returnedLines[]`, matched to order lines by SKU;
   - `related_shipment_id` by `relatedAwb`.
3. Kind: the body's kind wins. A difference is corrected and audited as `commerce.shipment_kind_corrected`. This is
   allowed only before the final event.
4. Parties: `Parties.findByCode(provider | carrier)`. An unknown code means `CommerceRejected`; a change is audited.
5. Append to `status_history`, rebuild the derived COD entries (7.3), then apply per 6.1.

`shipments/cod_changed`:
1. Resolve the shipment; absent means `CommerceRetryLater` (the body has no order id).
2. Append `{seq, source, oldMinor, newMinor, changedAt, reason, providerEventId}` unless `seq` is present.
3. Rebuild the derived entries.
4. Audit `commerce.shipment_cod_changed` `{seq, old, new, beforeOutForDelivery}`.
5. When the shipment is final and still waiting for a gap (8.4), re-run the completeness check.

### 8.4 Sequence gaps and the sweep

The job runner may process events of one shipment in any order, for example a DELIVERED before an earlier
`cod_changed`. Posting would then use a wrong expected COD.

Completeness check before submitting:
`{seq of status_history} ∪ {seq of explicit cod_history} = {1..final_sequence}`.

While it fails:
- nothing is submitted;
- the journey shows the event as NOT_SUBMITTED, "waiting for courier events";
- every later event re-runs the check.

The internal job `commerce.sweep-shipments {entityId}` handles gaps that never fill:
- It is enqueued with `enqueueOnce("commerce.sweep-shipments", entityId + ":" + to, ...)` by commerce's
  `ClockAdvanceListener`, and by the seed builder after a replay.
- It submits final shipments whose gap is older than `app.commerce.gap-grace-business-days` (default 2), measured from
  `last_event_on` in the entity calendar, with what is known. Audit `commerce.posted_with_gap` `{missing: [...]}`.
- It retries blocked postings whose cause was fixed.
- It is optional in R1: the seeded stream always completes. Cut it first if time is short.

## 9. Cut-over backfill (`ReferenceOrderBackfill`)

Input: `backfill-orders.jsonl` (generator.md 5.3). Each record is an order (Shopify body) plus the final
`shipments/status` body of its parcel with a `timeline` array. The default world has 176 Swift orders whose parcels
were final in October.

Per record, with the entity bound (`EntityScope.runWithAll`):
1. Parse the order (7.1, 7.2). `ordered_on >= cut_over_date` is rejected ("ordered on or after cut-over"). An entity
   without a cut-over date rejects everything.
2. Insert the order with `source = BACKFILL`, `reference_only = true` and `connector_id` null (`on conflict do nothing`
   on the store id; a skip counts as `alreadyPresent`). Its status comes from the parcel's final status.
3. Insert the shipment:
   - `status_history` from `timeline` (applied = true);
   - `initial_cod_minor = codAmountMinor`;
   - the final fields, dates and `last_sequence` from the final body;
   - `ofd_sequence` and `final_sequence` from the timeline;
   - lines and delivered quantities as in 8.3;
   - `cod_due_minor` per 7.8.

   COD changes before cut-over are not in the file, so `cod_history` is `[]`.
4. No business event, ever. The go-live open items (`SHIPMENT:{awb}` from `opening-items-swift-pending-cod.csv`)
   belong to the ledger's go-live.
5. A single audit event `commerce.backfill_imported` `{ordersImported, shipmentsImported, alreadyPresent, rejected}`.

The result: the October Swift statement and its re-issue find every pre-go-live AWB (`v_shipment.reference_only`), so
UNKNOWN_SHIPMENT stays at zero (R1 tour step 5). The money state of these shipments comes from the go-live items
(rows 12-15 of 6.3).

## 10. Field encryption and blind indexes

### 10.1 Format

- **Envelope**: AES-256-GCM with a fresh 12-byte nonce. Stored value: `nonce || ciphertext || tag(16)` in
  `customer_name_enc` and `customer_phone_enc`, with `pii_key_id` naming the data key.
- **AAD**: `"commerce.sales_order.customer_name"` or `"...customer_phone"` (field only). Row ids are left out on
  purpose: sandboxes copy ciphertexts with remapped ids, and an id-bound AAD would not decrypt there.
- **Key**: from `MIZAN_DATA_KEY` (base64, 32 bytes) with key id `MIZAN_DATA_KEY_ID`. Compose sets a dev-only default
  that is labelled as such and never real (SPEC 2.x connector secrets use the same key).
- **Rotation (R2)**: a job re-encrypts rows whose `pii_key_id` is not current.
- **Blind index**: `HMAC-SHA256(bidxKey, field + ":" + normalised value)`, where
  `bidxKey = HKDF-SHA256(MIZAN_DATA_KEY, info "mizan/blind-index/v1")`.
  - The name is normalised with `ArabicText.normalizeForMatch(first + " " + last)`.
  - The phone is normalised to E.164 after `ArabicText.canonicalize` and keeping digits only:
    - Egyptian `01xxxxxxxxx` becomes `+201xxxxxxxxx`;
    - `0020...` becomes `+20...`.
  - Decision D5: a deployment-wide index key, separated by field, rather than one per tenant, so sandbox clones keep
    valid indexes. Equality across tenants is visible only to the database owner.

### 10.2 Use

- R1 never decrypts.
- Matching (duplicate customers, refund matching in R2) uses the blind indexes only.
- Full reads arrive in R2 behind a new permission `commerce:pii-read`, each read audited as
  `commerce.customer_pii_read`.
- Until the platform provides a shared service (section 17), the implementation is a module-internal `PiiCipher` in
  `app.mizan.commerce.pii`, configured from `app.data-key` / `app.data-key-id`. It fails at startup when
  `app.auth.mode=prod` and the key is the dev default.

### 10.3 Display label

`customer_label` = the initial of the first name, a dot, the initial of the last name, a dot, then `···` and the last 3
phone digits (for example `M.S. ···821`; initials only when there is no phone). It is computed at ingest. It is the
only customer text the API returns in R1.

## 11. REST endpoints (SPEC 5.3: 5, all GET)

All endpoints:
- carry `@PreAuthorize("hasAuthority('commerce:read')")` and the tag `Commerce`;
- document the optional `X-Mizan-Entity` header;
- resolve the entity with `EntityContext.requireEntityId()`;
- read only commerce views, plus the other modules' `v_*` views for the journey, in one read-only transaction.

Errors are problem+json. Validation failures are 400 with `errors`. A 404 is returned for ids outside the entity, so
another entity's ids do not leak.

### 11.1 `GET /api/orders` returns `CursorPage<OrderSummary>`

Parameters:
- `cursor`;
- `limit` (1-200, default 50);
- filters `status`, `paymentMethod`, `referenceOnly`, `from` and `to` (on `ordered_on`, inclusive), and `q` (1-64).

Build the WHERE clause from the filters that are present: no `:x is null or` patterns. Query:

```sql
select o.*, f.id as f_id, f.awb as f_awb, f.kind as f_kind, f.status as f_status, f.money_state as f_money_state,
       (select count(*) from commerce.v_shipment s where s.order_id = o.id) as shipment_count
from commerce.v_order o
left join lateral (select s.id, s.awb, s.kind, s.status, s.money_state from commerce.v_shipment s
                   where s.order_id = o.id and s.kind = 'FORWARD' order by s.id desc limit 1) f on true
where o.entity_id = :entity [and o.status = :status] [and o.payment_method = :pm] [and o.reference_only = :ro]
  [and o.ordered_on >= :from] [and o.ordered_on <= :to]
  [and (o.order_number_normalized = :qn or o.external_id = :q
        or exists (select 1 from commerce.v_shipment s where s.order_id = o.id and s.awb_normalized = :qn))]
  [and (o.ordered_at, o.id) < (:cursorAt, :cursorId)]
order by o.ordered_at desc, o.id desc
limit :limit + 1
```

`:qn = Awb.normalize(q)`. The index `sales_order_list_idx` serves the sort.

### 11.2 `GET /api/orders/{id}` returns `OrderDetail`

1. Read `v_order where id = :id and entity_id = :entity`; none means 404 `order_not_found`.
2. Lines from `v_order_line` by `line_no`; shipments from `v_shipment` by `id`.
3. `version` from `commerce.sales_order` (own base table).
4. `tags` and `note` from the base table.

### 11.3 `GET /api/shipments` returns `CursorPage<ShipmentSummary>`

Parameters:
- `cursor`, `limit`;
- `kind`, `status`, `moneyState`, `providerPartyId`, `carrierPartyId`, `orderId`, `referenceOnly`;
- `from` and `to` (on `picked_up_on`, inclusive);
- `q`: matches `awb_normalized = :qn` or `order_number_normalized = :qn`.

Query `v_shipment` with `entity_id = :entity` and keyset `id < :cursor`. The `moneyState` filter runs on the projected
column, which means a scan; that is acceptable at R1 volumes.

### 11.4 `GET /api/shipments/{id}/money-journey` returns `MoneyJourney`

1. `shipment` comes from `v_shipment` (404 `shipment_not_found`) and `order` from `v_order`.
2. `lines` from `v_shipment_line`, `codChanges` from `v_cod_change`, and `timeline` from `shipment.status_history`
   (own base table).
3. `businessEvent`:
   - read `ledger.v_business_event where event_key = v_shipment.business_event_key`;
   - status PENDING, POSTED or FAILED as stored there;
   - NOT_SUBMITTED when the key has no row yet;
   - null when `business_event_type` is null;
   - the journal number comes from `ledger.v_journal`.
4. `journals`:
   - `ledger.v_posting where open_item_key = :key`, joined to `ledger.v_journal`;
   - `itemAmountMinor` is the sum of the journal's postings on the key;
   - `reversed = reversed_by_journal_id is not null`;
   - ordered by document date, then number.
5. `openItems`: `ledger.v_open_item` for the key, plus every `REMIT:%` item posted by a journal that credited the key.
6. `settlements`: `settlement.v_settlement_line where shipment_id = :id`, joined to `intake.v_statement` for
   `statement_key`.
7. `exceptions`: `disputes.v_exception where shipment_id = :id`, by trigger date.
8. `steps`, built in Java. Each stage is DONE, CURRENT, PENDING or SKIPPED:
   - ORDERED (ordered on, total);
   - PICKED_UP;
   - OUT_FOR_DELIVERY;
   - the final stage (DELIVERED, PARTIALLY_DELIVERED, RETURNED or LOST, with `cod_due_minor`);
   - POSTED (journal number; SKIPPED when the state posts nothing);
   - REMITTED (the statement key of the clearing journal; amount = the credit on the item);
   - BANKED (the bank reference of the REMIT item's clearing journal);
   - then EXCEPTION, CLAIMED, RECOVERED, WRITTEN_OFF or EXPIRED when an exception exists.

   The steps are SKIPPED for reference-only shipments, whose history before go-live is not in the books.

During the parallel build, other lanes' views may not exist yet in a lane copy. `JourneySources` checks
`to_regclass('ledger.v_business_event')` and the other source views once per start, and returns empty lists or null
for missing sources. After integration all of them exist.

Screen 6 and R1 tour step 4 read this endpoint. A seeded delivered COD order must show:
- the delivery journal (`journals[0]`, `sourceModule = commerce`, `itemAmountMinor = codFinal`);
- its open Cash-at-courier item (`openItems`: the SHIPMENT key with `closedOn` null).

### 11.5 `GET /api/products` returns `PageResponse<ProductDto>`

Parameters: `q` (SKU or name, `ilike` on `sku`, `name_en` and `name_ar`), `category`, `active`, `page`, `size`
(1-200).

```sql
select p.*, c.unit_cost_minor, c.currency as cost_currency, c.effective_from as cost_effective_from
from commerce.v_product p
left join commerce.v_product_cost c on c.product_id = p.id and c.entity_id = :entity
     and c.effective_from <= :today and (c.effective_to is null or c.effective_to >= :today)
where ... order by p.sku offset :offset limit :size
```

`:today` comes from `AppClock.today()`, plus a `count(*)` for `total`.

## 12. Jobs, events, audit

- Jobs:
  - none of SPEC 4.2;
  - internal: `commerce.sweep-shipments {entityId}` (8.4).
- Events submitted: the six of SPEC 4.3 (5, 7.9).
- SSE: none in R1. Screen 5 polls; a `commerce` topic can come in R2.
- Audit actions, all `recordForEntity` except product actions, which are tenant-wide:

| Action | Subject | Data |
|---|---|---|
| `commerce.order_received` | order | orderNumber, referenceOnly, totalMinor, inboxId |
| `commerce.order_updated`, `commerce.order_edit_ignored` | order | updatedAt, inboxId |
| `commerce.order_cancelled`, `commerce.order_cancelled_after_pickup` | order | reason, awbs |
| `commerce.order_status_changed` | order | from, to |
| `commerce.shipment_created` | shipment | awb, kind, source topic |
| `commerce.shipment_status_changed` | shipment | from, to, seq, providerEventId |
| `commerce.shipment_status_normalised`, `commerce.shipment_event_rejected`, `commerce.shipment_kind_corrected` | shipment | seq, courier value, reason |
| `commerce.shipment_cod_changed` | shipment | seq, old, new, beforeOutForDelivery |
| `commerce.business_event_submitted` | shipment | eventType, eventKey, amount |
| `commerce.posting_blocked`, `commerce.posted_with_gap`, `commerce.cost_missing` | shipment | reason, missing seqs, sku |
| `commerce.product_created`, `commerce.product_updated`, `commerce.product_cost_recorded` | product | sku, effectiveFrom, revision |
| `commerce.backfill_imported` | entity | counts |

## 13. Edge cases

1. **Duplicate delivery of a webhook** (same provider event id): the platform inbox marks it DUPLICATE, so commerce
   never sees it. **Re-processing the same inbox row** after a crash: replays are no-ops by `seq` or `updated_at`, and
   the ledger's unique event key absorbs a second submit.
2. **Out of order across topics**:
   - a status event before the order: retry later;
   - a status event before the fulfillment: the shipment is created from the courier body and the fulfillment only
     fills gaps;
   - `orders/updated` before `orders/create`: create-or-update, so the late create is stale.
3. **Out of order within a shipment**: the highest sequence wins, late events only fill dates and history, and posting
   waits for gaps (8.4).
4. **Cancellation after pickup**: the order is CANCELLED, the shipment continues and posts by its own final state. The
   audit flags it. A delivered cancelled order is real revenue: the courier collected.
5. **Store edit after fulfillment**: lines and amounts are kept, and the edit is audited as ignored. The courier's COD
   is what counts.
6. **COD raised before OFD** (negative concession) is allocated like a cut. **COD changed after OFD** never explains a
   lower collection: the item keeps the gap, settlement raises SHORT_COLLECTION, and disputes claims it.
7. **Partial delivery of one unit of a multi-unit line**: delivered gross is HALF_UP pro rata, matching the generator.
8. **Exchange for a cheaper item** (negative COD): posting is blocked as an R2 customer refund. A **return pickup whose
   refund differs from the items' value** is blocked.
9. **Cut-over date changed during go-live setup**: while `go_live_state` is not LIVE, the build provides
   `commerce.recompute_reference_only(entity)`. It updates `reference_only` on orders and shipments, but only for
   shipments without a submitted event; otherwise it refuses with 409 `reference_only_posted`.
10. **Unknown SKU** on an order: a WEBHOOK product is auto-created, with name from `title`, no cost
    (`cost_missing` at posting).
11. **Unknown courier party code**: `CommerceRejected`, and the inbox row is FAILED in the replay view. Add the party,
    then replay.
12. **Second forward shipment** of an order (split shipment): shipping and deposit are applied once (7.6).
13. **LOST then found**: allowed (6.1). LOST posts nothing; the found parcel posts as usual.
14. **AWB reuse across entities**: allowed (unique per entity). Within an entity a reused AWB is the same shipment, so
    a different order id on a courier event is `CommerceRejected` (`awb_belongs_to_another_order`).
15. **Order and shipment in different entities**: impossible (composite foreign keys).
16. **Presentment currency different from the shop currency**: rejected in R1.
17. **Zero-amount order** (100% discount, free shipping): allowed. The COD is 0, so the delivery posts COGS only;
    OrderDelivered with `codFinal 0` balances.
18. **Webhook PII at rest**: raw payloads, including names and phones, stay in `public.webhook_inbox` (platform). See
    section 17.

## 14. Who reads commerce

| Reader | Reads | For |
|---|---|---|
| settlement | `v_shipment` (awb_normalized, order_number_normalized, expected_cod_minor, cod_due_minor, final_cod_minor, refusal_fee_minor, declared_weight_grams, zone, carrier_party_id, kind, status), `v_cod_change`, `v_shipment_line` | line-to-shipment matching, fee audit, SHORT_COLLECTION, STATUS_CONFLICT |
| disputes | `v_shipment` (status, picked_up_on, last_event_on, provider_party_id) | LOST_PARCEL detection (no event for N business days after pickup), evidence packs |
| reporting | `v_order`, `v_shipment` (money_state, kind), `v_shipment_line` | waterfall (exchanges and return pickups net), cockpit, Cash-at-courier aging |
| profitability (R2) | `v_order`, `v_order_line`, `v_shipment_line`, `v_product_cost` | contribution margin |
| ledger (go-live tie-outs) | `v_shipment` (reference_only, awb_normalized) | pending-COD items belong to known shipments (invariant) |

## 15. Test plan

### 15.1 Unit tests (Surefire)

- `AwbTest` (done): normalisation cases, open-item key.
- `CommerceEventsTest` (done): keys, event selection matrix, balanced payloads, JSON member names.
- `ShipmentStateMachineTest`: every allowed and forbidden transition of 6.1, out-of-order folding (a permutation test:
  all 120 orders of a 5-event timeline give the same final row), guards that normalise status from quantities.
- `CodHistoryTest`:
  - expected COD with and without OFD, multiple OFDs, inclusive boundary;
  - derived STATUS_EVENT entries rebuilt order-independently (late `cod_changed` removes one).
- `AmountsTest`:
  - decimal-string parsing with UNNECESSARY;
  - VAT split;
  - concession allocation with sign and remainder;
  - partial HALF_UP;
  - exchange and return-pickup pricing and their guards;
  - shipping and deposit once per order;
  - `cod_due_minor` table (7.8).
- `EventBuilderTest`: one case per row of 7.8 and per planted case of generator.md 7, built from `WorldGenerator`
  output. Asserts each payload balances and `codFinal == cod_due_minor`.
- `CustomerPiiTest`:
  - envelope round trip;
  - a tampered tag or wrong AAD fails;
  - bidx deterministic per field and different across fields;
  - E.164 normalisation of Arabic-Indic and local forms;
  - the label mask.
- `ShopifyBodyParserTest` and `CourierBodyParserTest` on `WebhookBuilder` bodies (test-only use of the generator).

### 15.2 Integration tests (Failsafe)

- `CommerceContractIT` (done, 10 tests):
  - migrations;
  - SPEC columns and order;
  - security_invoker and read-only views;
  - forced RLS plus entity policies;
  - grants;
  - SQL/Java normaliser parity;
  - view projection (expected COD boundary, `v_cod_change` flags, `v_order_line` sums, `v_product_cost` revisions,
    entity isolation);
  - clone steps with remapped ids and sandbox deletion;
  - the five endpoints (501, 403, 401, 400);
  - OpenAPI under the Commerce tag.

  The build replaces the 501 assertions with real responses.
- `OrderWebhookIT`:
  - create, update and cancel;
  - stale updates ignored;
  - lines replaced only before fulfillment;
  - cancel cascades to CREATED shipments;
  - the reference-only flag at the cut-over boundary (Oct 31 vs Nov 1).
- `ShipmentWebhookIT`:
  - fulfillment then statuses;
  - status before fulfillment;
  - DELIVERED before an earlier `cod_changed` (posting waits, then submits once with the concession);
  - a contradiction recorded and not applied;
  - kind correction;
  - unknown party rejected;
  - retry-later for an unknown order.
- **`ShipmentStateMachineIT`**, the SPEC 8 state-machine test. It replays, through the processors, the
  `webhooks.jsonl` events of the R1 tour's shipments from the default world:
  - a plain delivered COD order;
  - NE7204109229 (COD edit before OFD);
  - NE7204109219 (partial);
  - NE7204109289 (refusal fee);
  - NE7204109141 (short collection: `cod_due 1,097.00`, final collected 897.00);
  - NE7204107825 (exchange);
  - NE7204107999 (return pickup);
  - NE7204108120 (cash collection).

  It asserts every intermediate `status` and `money_state` (AWAITING_PICKUP, IN_TRANSIT, final). It asserts each
  `expected_cod_minor`, `cod_due_minor` and submitted event (type, key, balancing payload), and that each event is
  submitted exactly once even when the events are replayed twice in shuffled order. With the ledger present
  (integration), it continues to REMITTED and BANKED by inserting the settlement and bank journals.
- `BackfillIT`:
  - `backfill-orders.jsonl` gives 176 reference-only orders and shipments and zero business events;
  - every AWB resolves in `v_shipment`;
  - a rerun gives `alreadyPresent = 176`;
  - a record on or after cut-over is rejected.
- `CommerceEndpointsIT`:
  - cursors (no duplicate or missing row across pages);
  - every filter;
  - 404 for another entity's ids;
  - `X-Mizan-Entity` scoping;
  - products with the effective cost on `:today`.
- `MoneyJourneyIT` (integration phase, R1 tour step 4): the journey of a seeded delivered COD order shows its delivery
  journal and the open Cash-at-courier item; an exchange and a return pickup net correctly.
- `ConcurrencyIT` (integration phase, SPEC 8): the same courier event delivered in parallel through the intake, and
  two different events of one shipment in parallel, give one business event and one consistent row (the order-row
  lock).

### 15.3 Commands (lane copy)

```bash
JAVA_HOME="C:/Program Files/Java/jdk-25.0.4.1" bash /d/Freelance/_shared/heavy.sh ./mvnw -B verify \
  -Dtest='app.mizan.commerce.**' -Dit.test='app.mizan.commerce.**' \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false > target/commerce-it.log 2>&1
```

With these patterns Surefire also runs the ITs and Failsafe also runs the unit tests. Both pass; the doubling is
harmless.

## 16. Decisions

| # | Decision | Why |
|---|---|---|
| D1 | Products tenant-wide, costs per entity, effective-dated and append-only with revisions | one SKU master; costs are in the functional currency; corrections stay auditable |
| D2 | `cod_history` and `status_history` as JSON arrays on the shipment | SPEC 5.3; one row lock covers the whole shipment; views expose the COD history as rows |
| D3 | `shipment_line` child table for delivered quantities | integrity (composite FKs), a view of its own; counted under `sales_order_line` |
| D4 | `money_state` placeholder in V31; final in V33 (ledger) plus `R__` (disputes), fallback plpgsql | a V3x view cannot reference V4x-V7x views on a fresh database |
| D5 | Deployment-wide HMAC key for blind indexes; AAD without row ids | sandbox clones keep valid ciphertexts and indexes |
| D6 | The highest courier sequence wins; terminal contradictions are recorded, not applied | late events never regress state (PRODUCT 3) |
| D7 | Expected COD = last value at or before the (latest) OFD sequence; `codFinalMinor` = what the courier owes, not what it reports | short collections stay on the Cash-at-courier item so disputes can claim them; legitimate pre-OFD edits change revenue |
| D8 | Concessions allocated over lines by largest remainder; shipping untouched | generator rule; revenue follows what the customer paid |
| D9 | Posting waits for sequence gaps; the sweep posts after a grace period | out-of-order processing cannot post a wrong COD |
| D10 | Additive payload members: `currency`, `depositAppliedMinor`, `shippingTaxCode`, `taxCode`, `orderId`, `relatedShipmentId`, `providerPartyId` (CashCollected) | deposits and prepaid orders balance; tax returns need the shipping tax code; the CashCollected item needs its party |
| D11 | Payload `awb` normalised; open-item key `SHIPMENT:{awb_normalized}` | one key across commerce, intake, settlement and the go-live items |
| D12 | No `now()` in commerce SQL; timestamps supplied by Java | ADR-006 scanner; business dates via `:today` |
| D13 | MoneyState adds AWAITING_PICKUP, CLOSED (nothing open) and CANCELLED to the PRODUCT names | every shipment has a state, including before pickup and settled-before-go-live |
| D14 | Customer email and address not stored; API shows only a masked label in R1 | data minimisation; decryption is R2 behind a permission |
| D15 | The fulfillment's kind is inferred (`.1` = FORWARD) and the courier feed corrects it | the Shopify body has no kind |
| D16 | Webhook entity from `connector.config.entityId`, else the primary entity | the platform `connector` is tenant-wide |
| D17 | Shipments listed by id (UUIDv7) descending; orders by `ordered_at` | stable keysets; orders sort by business time, which backfilled rows need |
| D18 | Clone functions schema-qualified in `public` | `platform_clone_tenant` calls `%I(...)` with `search_path = public` |
| D19 | The status machine is incremental: an event applies only with a higher sequence and an allowed transition; a late event is kept with `applied=false` and only refills dates | one row lock per event, no refold; dates still come from their own events |
| D20 | `last_sequence` counts status events only; completeness = status sequences plus explicit `cod_changed` sequences cover 1..final | the courier shares one sequence counter between both topics |
| D21 | The final `status_history` entry also keeps `collectedCodMinor`, `refusalFeeMinor`, `returnReason`, `lines[{sku, quantity, deliveredQuantity}]` and `returnedLines` (additive JSON members) | the sweep re-prices from the row alone |
| D22 | Frozen means `cod_due_minor` is set; a blocked posting (`commerce.posting_blocked`) leaves the row unfrozen and the line amounts untouched, and the sweep retries it | a fix of the cause (a cost, a tax code) posts without a new courier event |
| D23 | A FORWARD DELIVERED/PARTIALLY_DELIVERED label is normalised by quantities (all, none, mixed); PARTIALLY_DELIVERED of another kind is rejected | 6.1 guards; audited as `commerce.shipment_status_normalised` |
| D24 | The initial COD of a fulfillment-created FORWARD shipment is total minus delivered deposits (COD) or 0 (PREPAID); otherwise the first courier event's `codAmountMinor` | the store knows the amount before the courier does |
| D25 | Exchange BACK lines are priced from the related forward shipment's delivered lines, else the order lines; OUT replacements are split by list price x qty; a negative exchange COD is blocked (`cheaper_exchange_is_a_refund`) | 7.5; refunds are R2 |
| D26 | `GET /api/shipments` takes an additive `awb` filter (exact, normalised); `MoneyJourney.OpenItemRef` gains an additive `id` | the R1 tour opens a shipment by AWB; the web links the ledger item |
| D27 | The order status ignores EXCHANGE, RETURN_PICKUP and CASH_COLLECTION shipments (6.2) | the order is about what was shipped to the customer |

## 17. Needs from the integrator and other lanes

1. **Platform**: a shared field-encryption service (`platform.crypto`: AES-GCM envelope with key id plus HMAC blind
   index, keyed from `MIZAN_DATA_KEY`), so commerce and connector secrets share one implementation. Until then commerce
   uses its internal `PiiCipher` (10.2).
2. **Flyway**: approval for a commerce-owned repeatable migration `R__commerce_money_state.sql` (4.3). Otherwise
   commerce uses the plpgsql fallback.
3. **Ledger lane**:
   - `BusinessEvents.submit` and `BusinessEventDraft`;
   - posting rules for the six commerce events, including `depositAppliedMinor` (Dr CUSTOMER_DEPOSITS) and the
     credit-side Cash-at-courier item of a return pickup;
   - the `business_event` clone step must remap the uuid inside event keys (`OrderDelivered:{shipmentId}`);
   - the tax code view for 7.2, or confirmation that commerce keeps a constant R1 map.
4. **Seed builder**:
   - create `SHOPIFY_MOCK` and `COURIER_FEED_MOCK` connectors (optionally `config.entityId`, `config.trackingCompanies`);
   - call `ProductCatalog` from `seed/catalog/products.json` (price as `listPriceMinor`, cost as a SEED cost from
     2026-01-01);
   - call `ReferenceOrderBackfill` with `backfill-orders.jsonl` before replaying `webhooks.jsonl` through
     `WebhookIntake`.
5. **Platform text**: a shared reference normaliser (`ArabicText.normalizeReference` or similar) with the exact rule of
   4.2, for intake, settlement and banking Java. They may call `commerce.fn_normalize_awb` from SQL meanwhile.
6. **OpenAPI / web**:
   - regenerate the TypeScript client (5 operations under tag `Commerce`);
   - optionally a global `OperationCustomizer` adding `X-Mizan-Entity` to entity-scoped operations, instead of the
     per-method `@Parameter`.
7. **Webhook inbox PII**: `public.webhook_inbox.payload` keeps customer names and phones in clear. The platform should
   redact or purge processed payloads after a retention period (R2 at the latest).

## 18. Seed hooks

The seed builder (and tests) drive commerce through these entry points only; all of them join the caller's
transaction and need the tenant bound and the entity in scope (`EntityScope.callWithAll`).

| Hook | What it does | Idempotent |
|---|---|---|
| `ProductCatalog.upsertProducts(List<ProductUpsert>)` | the SKU master (tenant-wide) | yes (update by SKU) |
| `ProductCatalog.recordCosts(entityId, List<ProductCostEntry>)` | standard unit costs, SEED source from 2026-01-01 | yes (identical repeat skipped) |
| `ReferenceOrderBackfill.importReferenceOrders(entityId, records)` | `backfill-orders.jsonl` (176 records in the default world): reference-only orders and their final parcel, priced, no event; a record ordered on or after cut-over is listed in `rejected` | yes (`alreadyPresent`) |
| `WebhookIntake` with `webhooks.jsonl` | the November store and courier events through `SHOPIFY_MOCK` and `COURIER_FEED_MOCK` | yes (inbox dedupe, sequence guard, event keys) |
| `CommerceSeedHooks.backfillFromSources(entityId)` | pulls every `StoreOrderSource` bean (SPI) page by page into the backfill | yes |
| `CommerceSeedHooks.sweepShipments(entityId)` | re-prices final shipments waiting for a sequence gap; after `app.commerce.gap-grace-business-days` (default 2) business days from the last event it prices with the gap and audits `commerce.posted_with_gap` | yes |
| jobs `commerce.backfill`, `commerce.sweep-shipments` (payload `{"entityId"}`) | the same two hooks as jobs; a `ClockAdvanceListener` enqueues the sweep per entity and new business date (dedupe `entityId:date`) | yes |

Order of a seed build: connectors, products and costs, `importReferenceOrders`, then `webhooks.jsonl` through the
intake. Webhook-created products (`source = WEBHOOK`) are updated, not duplicated, by a later `upsertProducts`.
