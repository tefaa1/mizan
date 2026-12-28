# R2 lane COM: decisions

Decisions taken while building commerce and intake for R2a-R2c, where the specs left a choice open or the lane could
not follow the spec exactly.

## Commerce

- Refunds (r2a 2.3): `RefundService` owns the lifecycle. `GET /api/refunds` answers a `PageResponse` (the R1 list
  shape), not a cursor page. `?id=` answers a page of one row. `PUT /api/refunds/{id}` with `If-None-Match: *`
  creates the refund; a second create on the same id answers 412 `refund_exists` instead of an `@Idempotent` replay.
- Refund numbers `RFD-{entityCode}-{yyyy}-{seq:6}` are taken under a transaction advisory lock per entity and year.
- The payee is encrypted with `PiiCipher`, AAD field names `refund_payee_name` and `refund_payee_account`, plus a
  blind index and last4. Payables must decrypt it with the same field names.
- Pricing: a refund needs a delivered FORWARD shipment (422 `order_not_delivered`). Quantities are capped at
  delivered minus already refunded. Amounts are the HALF_UP pro-rata share of the delivered line. Cost is
  `fn_sku_costs_at(entity, delivered_on)` times qty. `returned_on` is required when a line restocks. The return window
  is `settings.commerce.returnWindowDays` (default 14). `COURIER_CASH` answers 422 `use_return_pickup`.
- On approval: TRANSFER goes APPROVED (credit `REFUNDS_PAYABLE`, open item `REFUND:{orderId}`); STORE_CREDIT goes
  STORE_CREDIT; ORIGINAL_PAYMENT goes PAID through `GATEWAY_CLEARING` with open item `PSPTX:{code}:{ref}`.
- Store refunds (`refunds/create`) on a delivered order create a REQUESTED `STORE_WEBHOOK` refund, idempotent on
  connector + external refund id, requested by the tenant's `system` user. On an order with no delivered forward
  shipment they submit `GatewayRefundIssued` (reason CANCELLED, RTO or UNDELIVERED) instead.
- Prepaid (r2c 4.5): `OrderDelivered` and `PartialDelivery` gained `prepaidMinor`, `paymentMethod` and `channel`.
  The R1 constructor is kept, so existing callers still compile. The prepaid amount is
  `min(captured - refunded, delivered + shipping - deposit)` and applies only on the first forward shipment. A prepaid
  order with nothing captured stays blocked (`prepaid_not_supported`).
- `profitability.orders-changed` is enqueued (dedupe per order) after delivery events and order status changes. Its
  handler belongs to the profitability lane.
- Landed cost (r2c 3.2): `commerce.apply-landed-cost` writes one LANDED `product_cost` row per SKU. A replay is a
  no-op (unique on the trigger event). The landed-row immutability trigger allows a DELETE only from a cascade
  (`pg_trigger_depth() > 1`), so sandbox tenant deletion still works.
- `fn_goods_in_transit` is implemented in V39_5_1. V39_7_1 re-creates the sales_order and product_cost clone
  functions with the R2c columns.
- The Salla processor is not built: `ConnectorKind` has no `SALLA_MOCK` (platform code).

## Intake

- All statement kinds are supported. R2 line records live in `app.mizan.intake` (not a `.lines` package) under a
  sealed `R2Line`. `MarketplaceLine` keys on `orderLineNo`.
- New `LineType` values (V49_3_1 widens the check): COUNT, PAYROLL, BALANCE, STOCK, DOCUMENT, SPEND, COD_CREDIT,
  PAYMENT_CREDIT, FEE, PAYOUT, CARRY_FORWARD_DEFICIT, CAPTURE, REFUND, CHARGEBACK, CHARGEBACK_REVERSAL,
  CHARGEBACK_FEE, SALE, RETURN, REIMBURSEMENT, RESERVE_HELD, RESERVE_RELEASED, CARRY_FORWARD.
- Oracle: a new COMPUTED tier for kinds with no declared totals (CASH_COUNT, PAYROLL, STOCK_SNAPSHOT,
  ISSUED_DOCUMENTS, AD_SPEND, BALANCE_REPORT). It passes when every row is valid and the file is not empty. CARD is
  checked like BANK. WALLET is checked by its running balance, PAYOUT by its gross-fee-net identity.
- CASH_COUNT: the statement ref `CNT-{entityCode}-{yyyy}-{seq:6}` is assigned by the pipeline under an advisory lock.
  `computed_totals` carries `countedMinor` and `countedAt`.
- camt.053 (.001.02 and .001.08) is read into the MT940 statement shape, with DTDs and external entities disabled.
  No XSD is bundled.
- Built-in templates CASH_COUNT_CSV, STOCK_SNAPSHOT_CSV_V1 and EG_ERECEIPTS_CSV_V1 ship as resources.
  `installSeedTemplates` also installs them; `IntakeSeedApi.installBuiltInTemplates()` installs them alone.
- Routing: CARD and CASH_COUNT go to `banking.process-statement`; WALLET, PAYOUT and MARKETPLACE go to
  `settlement.process-statement`; PAYROLL, STOCK_SNAPSHOT, ISSUED_DOCUMENTS and AD_SPEND go to new job types owned
  by their lanes; BALANCE_REPORT has no consumer.
- Web: the upload kind picker and the list filter offer every kind. The mapper still maps only the R1 five, because
  the generated field types are not regenerated yet.
- ISSUED_DOCUMENTS statements carry no counterparty: V49_3_1 widens `statement_counterparty_check`. AD_SPEND still
  needs its ad platform party.
- `IssuedDocumentLine.type` stays SALE or RETURN. The tax consumer maps them to RECEIPT and RETURN_RECEIPT.
- `CAMT053_V1` is not built in: a BANK template needs the bank's party, which only the seed knows. The reader,
  sniffing, fingerprint and DSL rule are in place, so GEN or the seed can install it with its bank party.
