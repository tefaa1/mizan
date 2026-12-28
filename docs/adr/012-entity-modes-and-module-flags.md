# ADR-012: Entity modes and module flags

- Status: accepted (R1)

## Context
Many merchants keep their books elsewhere (an accountant's system) and want Mizan for COD reconciliation, bank proof and
recovery: Finance-ops mode. Others want Mizan to be the books: Books mode (R2). The same deployment serves both, per
legal entity.

## Decision
- `legal_entity.mode` is FINANCE_OPS or BOOKS. Books mode is a superset.
- Controllers or methods annotated `@RequiresMode(EntityMode.BOOKS)` answer 404 (not 403) for an entity in Finance-ops
  mode, so Finance-ops users never see Books-only surface; `ModuleFlagsIT` proves it with a test-only controller in R1.
- In Finance-ops mode, journals touching the system of record (bank-side journals and the opening-balance clearing)
  are excluded from exports, and bank lines that the merchant books elsewhere are categorized "booked in the system of
  record" by bank rules.
- Each entity also carries its country pack (EG in R1; KSA in R2c), functional currency, time zone, business calendar,
  cut-over date and an RLS entity scope (`app.entity_ids`, a RESTRICTIVE policy that fails closed).
