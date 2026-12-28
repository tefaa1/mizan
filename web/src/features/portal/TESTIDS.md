# Portal: test ids (Q1/Q2/Q5 `/portal/spend`)

| Test id | Element | R2a tour step |
|---|---|---|
| `portal-nav-spend` | portal nav entry (`portal:spend`) | 7 |
| `portal-open-balance` | what the company owes the employee (Q1 openBalanceMinor) | 7 |
| `portal-advance-amount`, `portal-advance-purpose`, `portal-advance-submit` | advance request (Q5 ADVANCE, one Idempotency-Key per intent) | 7 |
| `portal-advance-result` | number and state of the request just sent | 7 |
| `portal-advances`, `portal-advances-<number>` | own advances | 7 |
| `portal-claims`, `portal-claims-<number>` | own claims | 7 |
| `portal-team`, `portal-team-<number>` | a line manager's team requests | 7 |
