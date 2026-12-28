# Financial statements test ids (screen 36, `/app/financial-statements`, print `/app/print/financial-statements/:statement`)

| Test id | Element | Tour step |
|---|---|---|
| `statements-tab-pl`, `statements-tab-bs`, `statements-tab-cf` | tabs (`?tab=`) | R2b 8 |
| `statements-from`, `statements-to`, `statements-compare` | period and comparison pickers (period ids from `GET /api/periods`) | (optional) |
| `statements-net-income` | P&L net income cell (`data-minor`) | R2b 8 |
| `statements-balanced` | balance sheet check, `data-balanced="true"` (screen and print view) | R2b 8 |
| `statements-partial-opening-tb` | warning when `openingBalanceClearingMinor` is not 0 | R2b 8 |
| `statements-unreconciled` | cash-flow difference to the change in cash (`data-minor`, 0 expected) | (optional) |
| `statements-print` | link to the print view of the current tab | R2b 8 |
| `statements-print-title` | print view title; the kit sets `dir="rtl"` on the print root for `lang=ar` | R2b 8 |
| `statements-line-<code>`, `statements-subtotal-<section>`, `statements-drill-<code>`, `statements-accounts-<code>` | lines (`data-minor`), subtotals, drill-down to accounts | (optional) |
| `statements-books-only` | empty state for Finance-ops entities (API 404 `books_mode_required`) | (optional) |
| `statements-unmapped` | accounts without a report line | (optional) |

The print view uses the kit's `print-lang-switch`. No element carries `data-ai-control` (ADR-014).
