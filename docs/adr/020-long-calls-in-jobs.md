# ADR-020: Jobs that wait for an outside service

- Status: accepted (R3 review). Extends ADR-007.

## Context
The job queue gives a job back after a five-minute lease. A live AI call may take longer, and the month-end rush waits
for minutes. The queue then ran the same job twice: a second paid model call, or a second measurement over the first.

## Decision
- A `JobHandler` may name its own `lease()`. The AI handlers derive theirs from the request timeout and the retries; the
  rush has a deadline of its own and a lease beyond it. SDK retries are 1.
- An action that must not happen twice leaves a committed mark before it starts. Match suggestions look for the trace
  event `MODEL_TURN_STARTED`, the rush for its start event in the audit log. A second delivery that finds the mark does
  not repeat the action: the suggestion falls back to the manual path with the reason `interrupted`, the rush records a
  failure.

## Consequences
- After a crash, the screen shows the run as running until the longer lease ends.
- A model call that was paid for but whose answer was lost is not retried by itself; a person can start a new run.
- The job's transaction holds a database connection during the model call. Acceptable for two low-volume assists.
