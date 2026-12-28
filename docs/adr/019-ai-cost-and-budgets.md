# ADR-019: What an AI call of unknown cost does to a budget and to a total

- Status: accepted (R3 review). Extends ADR-014.

## Context
Budgets summed `cost_usd_micros`. A live call whose cost is unknown (no price for the answering model, or no answer
because the connection broke) has no cost, so it counted as zero: budgets let more calls through, and pages showed
"$0.00". A missing number must stay missing, but a budget has to fail closed.

## Decision
- An `ai_call` row has two amounts. `cost_usd_micros` is the known cost, or null. `budget_usd_micros` (V173) is what the
  budgets charge: the known cost, or else an upper bound at the highest configured price per token kind; for a call
  without an answer, the whole prompt and `max_tokens` once per possible attempt.
- A request that never reached the service, and an error answer, are not charged.
- A live model without an entry in `app.ai.prices` fails the start-up.
- One unknown cost in a period makes that period's billed total unknown on the usage screen and on the Proof page. Both
  say how many calls have no known cost.

## Consequences
- A broken connection can use up a budget too early. That is the safe side; the usage screen shows why.
- Prices are configuration that a person must check against the provider's list (`docs/HUMAN_TASKS.md`).
