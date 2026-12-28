# ADR-002: Multi-currency posting model

- Status: accepted (R1 model; realized FX in R2a; revaluation in R2b). Written before the first ledger migration.

## Context
Egyptian merchants pay foreign ad platforms and suppliers in USD, KSA entities arrive in R2c, and Gulf currencies such
as KWD use three decimals. Amounts must stay exact, and both the transaction currency and the entity's functional
currency must balance.

## Decision
- A posting row is `(account, txn_currency, txn_amount_minor, functional_amount_minor, fx_rate_id)`, amounts `BIGINT`
  minor units, signed (+ debit, - credit). Minor units come from ISO 4217 (`Currencies.minorUnits`).
- Two balance rules per journal, both checked by the statement-level trigger (ADR-001): (1) the sum of
  `functional_amount_minor` is zero; (2) for every transaction currency, the sum of `txn_amount_minor` is zero.
- Cross-currency journals keep rule 2 with the **trading-account method**: each currency leg routes through a
  per-currency "Currency exchange (trading)" account (`CURRENCY_EXCHANGE_{CCY}`), so every currency nets to zero on its
  own and the functional difference lands in REALIZED_FX.
- **Functional-only lines** (zero transaction amount, non-zero functional amount) are allowed only for the posting-rule
  line kinds REVALUATION, REALIZED_FX and FX_ROUNDING; the AST models them explicitly and the trigger allows them only
  for those kinds. Rounding residue goes to FX_ROUNDING.
- `fx_rate` is effective-dated with its source; a posting records the rate it used.

## Consequences
- R1's seed is EGP-only, but the model-based ledger tests run USD (2 decimals) and KWD (3 decimals) sequences, a
  realized loss on payment, and a revaluation with its day-1 reversal across a period boundary.
- Reports in functional currency read `functional_amount_minor`; open items keep transaction-currency balances.

## Alternatives considered
- Functional-only ledgers (store the foreign amount as metadata): loses rule 2 and makes per-currency reconciliation
  impossible.
- A floating-point or `NUMERIC` amount column: rejected for exactness and speed; minor units in `BIGINT` cover every
  realistic amount.
