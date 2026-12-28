# R3 lane GEN: decisions and deviations from r3.md

- **Rush order numbers** start at `#SB20001`, not `#SB8435` (9.2): R2a's own-rider orders already use the latter.
- **`V19_9__ledger_r3.sql`** (`ledger.v_numbering_lag`) was written here because no ledger lane ran in R3.
- **Invariant samples in the rush** run with `set local enable_nestloop = off`. With the default planner settings one
  `ledger.fn_invariant_report()` took 92 s under the rush's load (2 checks in a run); now 13 checks, the slowest 9.8 s.
  "Every 5 s" (9.4) is therefore "every 5 s, or as often as the report allows"; the summary carries `invariantChecks`
  and `slowestInvariantCheckMs`.
- **Detector precision counts repeats as misses.** The detector raises DELIVERED_NOT_REMITTED for the open remainder of a
  short-collected parcel too, beside its SHORT_COLLECTION. The frozen labels name one of them, so its precision is 15/44.
  The labels and the lock stay as frozen; `unexpectedOnLabelledParcels` in `detector-eval.json` gives the context.
- **Not built:** the scale pack with its BACKTEST forecast runs (8.3, 8.5). Only `RushProfile.SCALE` exists in the pack;
  the endpoint runs the `tour` profile.
