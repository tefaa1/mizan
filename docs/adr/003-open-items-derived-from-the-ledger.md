# ADR-003: Open items are derived from the ledger

- Status: accepted (R1)

## Context
Everything Mizan explains is an open balance with a business key: a parcel's COD owed by a courier
(`SHIPMENT:{awb}`), a remittance in transit (`REMIT:{statementKey}`), a courier's payable after a negative statement
(`PROVIDER_AP:{statementKey}`), fee VAT waiting for its invoice (`FEEINV:{provider}:{yyyy-mm}`). Keeping these in a
separate subledger that is updated by application code would drift from the ledger.

## Decision
- Lines that touch a control account carry an **open-item key**. `ledger.open_item` holds one row per
  `(entity_id, account_id, item_key)` with its side (the sign of its first movement), current balance and dates.
- The posting service maintains `open_item` **in the same statement** that inserts the postings: a data-modifying CTE
  inserts the postings, pre-aggregates the change per key (ON CONFLICT cannot touch one row twice in a statement) and
  upserts the balances with keys sorted, which avoids deadlocks between concurrent posters.
- A balance never crosses zero: `CHECK` relative to the item's side (`MZ003`). A movement that would cross zero is
  split by the posting service: the part that closes the item stays on the key, the excess goes to the rule's overflow
  key (for example `OVERPAY:{statementKey}`); without an overflow key the post fails.
- Control accounts accept only postings with an open-item key (trigger).
- `GET /api/invariants` checks that every open item equals the sum of its postings.

## Consequences
- Matching, aging, overdue detection, claims, the cockpit and the waterfall all read `ledger.v_open_item` (with a
  partial index on non-zero balances) instead of recomputing from postings.
- Sandbox cloning copies `open_item` rows directly after the postings (ADR-009).

## Alternatives considered
- Recomputing balances from postings on every read: correct but too slow for the cockpit at scale.
- Application-maintained balances in separate transactions: rejected (drift, lost updates).
