# ADR-018: Discounts, prepayments and foreign bills in a payment run

- Status: accepted (R2a review). Extends ADR-002 and ADR-003.

## Context
One payment can close several bills, take early-payment discounts, net credit notes and use up a prepayment. The spec
described the allocation amounts in two ways that disagree once a discount exists, and a payment in the bill's own foreign
currency has an exchange difference but nothing to exchange.

## Decision
- An allocation's `amountMinor` is the amount of the open item it closes, **gross of the discount**. `discountMinor` and
  `whtMinor` say how much of it is not paid in cash. A bill's allocated total counts `abs(amountMinor)` once.
- A run takes the discount when its value date is on or before the deadline, pro rata for a partly paid bill.
- A cleared prepayment of the same party is netted as a negative `SUPADV:` allocation, oldest first, never beyond what
  other scheduled runs already use. It counts as settled at release and is given back when the payment fails. A bill that
  names its own prepayment settles it at approval instead.
- A party whose credits or prepayments cover its bills completely is skipped as `NET_NOT_POSITIVE`: no payment of zero.
- A line that settles an open item carries that item's functional value. When every line of a currency nets to zero in
  that currency, no trading legs are posted; the functional difference is one REALIZED_FX line with amount zero in it.

## Consequences
- The subledger check of the close compares released payments, not scheduled ones, with the ledger's open items, and
  covers advances and prepayments too.
- Withholding is computed on the bills' net less the credit notes' net; a prepayment does not reduce it.
