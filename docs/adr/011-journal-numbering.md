# ADR-011: Gapless journal numbers assigned after commit

- Status: accepted (R1)

## Context
Auditors expect gapless journal numbers per entity and year. Assigning them inside the posting transaction serializes
every poster on one counter and leaves gaps when a transaction rolls back.

## Decision
- Journals are inserted without a number. After commit, a single-runner job (`ledger.number-journals`, one
  deduplicated item per entity) takes a per-entity advisory lock and numbers unnumbered journals in
  `(created_at, id)` order as `{entityCode}-{yyyy}-{seq:6}`, through a function that is the only writer of the number
  columns.
- Numbers are immutable once set (`MZ008`); the close (R2b) is blocked until every journal of the period is numbered;
  the numbering lag is a metric.

## Consequences
- Posting throughput is not limited by a counter; `ConcurrencyIT` proves numbers are gapless after parallel posting.
- A journal is briefly visible without a number; screens show "numbering..." until it is assigned.
