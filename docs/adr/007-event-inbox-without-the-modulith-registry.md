# ADR-007: A transactional event inbox instead of the Modulith event-publication registry

- Status: accepted (R1)

## Context
A crash between a business change (a delivery recorded, a statement verified) and its journal must lose nothing, and a
retry must never post twice. Spring Modulith's event-publication registry would also give at-least-once delivery, but
it duplicates what an explicit inbox already provides and adds its own tables and semantics.

## Decision
- Producers insert their business event into `ledger.business_event` **inside their own transaction**
  (`BusinessEvents.submit`), with a unique `event_key`, so a retried producer is a no-op.
- The posting worker claims PENDING events with `FOR UPDATE SKIP LOCKED` in sequence order and posts them; the journal's
  `UNIQUE (business_event_id, generation)` makes posting exactly-once.
- The worker is woken by one deduplicated work item per tenant (`ledger.post-events`, `enqueueOnce`), which reuses the
  job queue's cross-tenant claim instead of a second poller that would need cross-tenant reads.
- Other cross-module commands are jobs in `work_item` (enqueued in the caller's transaction); external side effects
  (emails, exports) are jobs too. Spring application events are used only for after-commit, in-memory notifications
  such as SSE pushes.
- Only `spring-modulith-starter-core` is on the classpath, as STACK_NOTES advises when an explicit outbox exists.

## Consequences
- Each handler is idempotent and runs with its tenant and all of its entities bound.
- Dead jobs and failed events are visible (jobs admin, `GET /api/business-events`) and replayable.
