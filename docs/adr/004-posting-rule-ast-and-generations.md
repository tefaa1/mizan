# ADR-004: Posting rules as a typed AST, with generations

- Status: accepted (R1: system ruleset, read-only viewer; R2b: editor and simulation)

## Context
Business events (a delivery, a verified remittance, a bank match) must become journals in a way the merchant's
accountant can read and later change (revenue timing and VAT tax points are configurable assumptions). Scripting
languages in rules are hard to verify and dangerous; hard-coded Java postings cannot be versioned per country pack.

## Decision
- Rules are JSON documents parsed into a **sealed-interface AST** (`Rule`, `Condition`, `LineTemplate`, `AmountExpr`,
  `AccountExpr`, `KeyExpr`, line kinds NORMAL/REVALUATION/REALIZED_FX/FX_ROUNDING), evaluated with records and
  pattern-matching switches. There is no scripting: expressions are a closed set (payload paths, sums over arrays,
  constants, negation, account lookup by system key, key templates).
- A ruleset is versioned and effective-dated per entity and country pack (`posting.posting_ruleset`), with states
  DRAFT -> SIMULATED -> PROPOSED -> ACTIVE -> SUPERSEDED; exactly one version is effective for an entity and date. R1
  seeds the EG system ruleset and the OPENING ruleset ACTIVE and read-only.
- **Exactly-once posting with audited reposts.** A journal stores `(business_event_id, generation)`, unique. A repost
  (after a ruleset change, R2b) first reverses generation n, then posts generation n+1; a trigger rejects n+1 while n is
  live. A repost runs as a batch command with an idempotency key per (ruleset version, entity, period).
- The posting worker claims pending `ledger.business_event` rows with `FOR UPDATE SKIP LOCKED` in order, evaluates the
  rules, validates the draft (balance, control-account keys) and posts through the set-based statement.

## Consequences
- Producers send semantic payloads (SPEC 4.3) and never choose accounts.
- A failed event stays FAILED with its error and is visible in `GET /api/business-events`; a close check (R2b) blocks
  close while any is pending or failed.

## Alternatives considered
- A rules engine (Drools) or an expression language (SpEL/MVEL): rejected; too powerful to audit and verify.
