# ADR-001: The invariant lives in the database

- Status: accepted (R1)
- Deciders: Mizan maintainers

## Context
Mizan is a book of record for cash that is owed by couriers, in transit from them and sitting in banks. Every screen,
export and claim is derived from the ledger, so a single unbalanced journal or a silently edited posting would poison
everything downstream. Application-level checks alone are not enough: a bug, a hand-written SQL fix, a concurrent
writer or a future module could bypass them.

## Decision
The core rules are enforced by Postgres, with application checks in front of them for good error messages:
1. **Balance.** A statement-level `AFTER INSERT` trigger on `ledger.posting` reads the transition table and rejects the
   statement (SQLSTATE `MZ002`) unless every journal touched sums to zero in functional currency **and** per
   transaction currency (ADR-002). Because the trigger sees one statement, postings are written only by the posting
   service's single set-based `INSERT ... SELECT FROM unnest(...)`, never row by row and never through JPA.
2. **Append-only.** The app role has no `UPDATE` or `DELETE` on `posting` and may update only the numbering columns of
   `journal` through the numbering function (ADR-011). Corrections are reversals.
3. **Closed periods.** A trigger rejects postings into a CLOSED period (`MZ001`).
4. **One live journal per event.** `UNIQUE (business_event_id, generation)`; a trigger accepts generation n+1 only if
   generation n has been reversed (`MZ005`); `reverses_journal_id` is `UNIQUE` (`MZ006`).
5. **Open items never cross zero** (ADR-003): a `CHECK` on `open_item` (`MZ003`).
6. **Role separation.** Migrations run as `mizan_owner` in a short-lived JVM; the server connects as `mizan_app`
   (`NOBYPASSRLS`, no DDL), so `REVOKE` and RLS actually bind.

`GET /api/invariants` re-checks the same rules with queries (balanced journals, open items equal their postings, no
posting in a closed period, one live journal per event, gapless numbers, waterfall bands sum to the total). A
"break-the-guard" test drops the balance trigger in a scratch copy, inserts an unbalanced journal and proves the
invariant query reports it, so the gauges are known to turn red.

## Consequences
- Bulk posting must be set-based; this is also what makes the throughput target (>= 5,000 postings/s) reachable.
- Triggers must be statement-level so sandbox cloning (one `INSERT ... SELECT` per table) sees whole journals.
- Errors surface as problem+json types mapped from SQLSTATEs (`/problems/unbalanced-journal`, ...); the database's
  message is never echoed to clients.

## Alternatives considered
- Row-level deferred constraint triggers: simpler to write, but they fire per row and make bulk posting slow.
- Application-only validation: rejected; it cannot protect against other writers.
