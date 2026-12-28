# Commerce: test ids (screens 5 and 6)

Qualifiers follow SPEC 7: uuids as they are, codes and business keys kebab-cased with `q()`
(`web/src/features/commerce/testids.ts`, the same function as the tour's `q`).

## Screen 5, Orders and shipments (`/app/orders`)

| Test id | Element | R1 tour step |
|---|---|---|
| `orders-shipments`, `orders-orders` | the two DataTables (shipments are the default view; `?view=orders` for orders) | - |
| `orders-shipment-<shipmentId>` | a shipment row; Enter or click opens `/app/orders/<orderId>?shipment=<shipmentId>` | - |
| `orders-row-<orderId>` | an order row; Enter or click opens the order | - |
| `orders-money-state-<shipmentId>` | the money-state StatusChip (`data-state` = `MoneyState`) | - |
| `orders-view-shipments`, `orders-view-orders` | view switch | - |
| `orders-search` | AWB or order number (`q`) | - |
| `orders-filter-provider`, `orders-filter-status`, `orders-filter-money-state`, `orders-filter-kind`, `orders-filter-payment`, `orders-filter-reference`, `orders-clear-filters` | server-side filters, kept in the URL (`provider`, `status`, `moneyState`, `kind`, `payment`, `ref=only|live`) | - |

## Screen 6, Order money journey (`/app/orders/:id`)

| Test id | Element | R1 tour step |
|---|---|---|
| `order-money-journey` | the section holding every shipment's journey | 4 |
| `order-journal-<journalId>` | a journal of the journey (number, date, source, amount on the shipment; expands to its postings). Only the first shipment that lists a journal carries the id, so it is unique | 4 |
| `order-open-item-<q(itemKey)>` | the `<Money>` balance of an open item (`data-minor`, `data-currency`), e.g. `order-open-item-shipment-ne26112601` for `SHIPMENT:NE26112601` | 4 |
| `order-shipment-<q(awb)>` | one shipment's journey card | - |
| `order-steps-<q(awb)>`, `order-step-<q(awb)>-<q(stage)>` | the vertical timeline and its steps (`data-stage`, `data-state` = DONE / CURRENT / PENDING / SKIPPED); DONE and CURRENT steps link to their source (journal, statement, claim, exceptions) | - |
| `order-money-state-<q(awb)>` | the shipment's money-state chip | - |
| `order-postings-<journalId>` | the postings table of an expanded journal (`GET /api/journals/{id}`) | - |
| `order-settlement-<settlementLineId>`, `order-exception-<exceptionId>` | statement lines and exceptions of the shipment | - |
| `order-status`, `order-total`, `order-lines` | order header facts | - |

## Notes for the tour

- `OpenItemRef` (the money-journey payload) has no `id`, only `itemKey`: step 4 should locate the open item with
  `order-open-item-${q(item.itemKey)}` instead of `S.order.openItem(item.id)`. If the commerce lane adds `id` to
  `OpenItemRef`, the key-based id still works.
