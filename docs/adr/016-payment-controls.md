# ADR-016: Who may move money, and how much

- Status: accepted (R2a; amended by the R2 review)

## Context
A payment passes through several hands: somebody enters the bill, somebody approves it, somebody builds the run,
somebody approves the run, somebody releases the file. A control that looks at one step only can be walked around by
taking two steps under one name, by a time-boxed delegate, or by an amount in another currency.

## Decision
- **Separation follows the document, not the screen.** The last editor of a bill is its maker and cannot approve it. Only
  the preparer of a run adjusts and submits it; neither the preparer nor the submitter approves it; the releaser is none
  of preparer, submitter and approver. Refusals are 409 `segregation_of_duties` with a `rule`.
- **Caps are checked where money leaves.** Releasing a run and paying cash check the amount cap of the actor's grant
  (403 `amount_cap_exceeded`), before the step-up prompt.
- **Policy amounts are in the entity's functional currency.** Levels, auto-approval ceilings and caps compare the
  converted amount (latest SPOT rate on or before today). Without a rate the amount counts as unlimited: every level is
  needed, nothing is approved automatically and every cap is exceeded.
- **The payee is never taken from the request when the ledger knows it.** A tax payment requested by a person goes to the
  authority and account of its open item. A bill settles only its own party's advance or prepayment.
- **The fields that verify a payee are controls.** The call-back number needs `bankaccounts:approve` and cannot change
  while a bank change waits; the user and manager links need `admin:users`. Leaving them out keeps them; old and new
  values go to the audit log.
- Generated payment files are `PAYMENT_FILE` documents, readable with `payments:release` and audited, not exports.

## Consequences
- A company with fewer than three people in finance cannot run payments without a delegation. That is intended.
- A tenant that pays in a currency without a recorded rate gets the strictest path, not an error.
