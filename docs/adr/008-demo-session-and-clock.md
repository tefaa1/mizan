# ADR-008: Demo sessions and the business clock

- Status: accepted (R1)

## Context
The public demo must let a visitor act as seven different people on the same data, show deterministic seed values that
never drift with the real date, and let the tours move time forward (claim windows, escalation, overdue detection).

## Decision
- **One sandbox per demo session.** "Open the demo" and "Reset demo" claim a pre-cloned SANDBOX tenant from a warm pool
  of 3 (`platform_claim_sandbox`, `SKIP LOCKED`); the persona switcher re-issues the session JWT for the **same** tenant,
  so a match proposed by the analyst is still there when the finance manager logs in. Idle sandboxes are purged after
  24 hours and live sandboxes are capped (20).
- **Business date.** Each tenant has `tenant.as_of_date`, pinned by the seed to two business days after the last seeded
  month (2026-12-02). `AppClock.today()` reads it per request and per job; SQL receives it as `:today`. Business SQL never
  calls `now()` or `current_date` (enforced by `SqlContractTest`). Real timestamps (audit, jobs) stay wall-clock UTC.
- **Advance N business days** (`demo:clock`, held by the admin persona; SANDBOX tenants only) moves the date with the
  primary entity's calendar through a SECURITY DEFINER function, audits it, and enqueues `platform.clock-advanced`,
  whose handler runs every module's `ClockAdvanceListener` (claim expiry, escalation, overdue detection).
- The header always shows the business date and a "Simulated data" badge.

## Consequences
- Screenshots, tours and README numbers are reproducible: the seed's values are the same on any day.
- "Nightly" work happens on clock advances, not on the real night.
