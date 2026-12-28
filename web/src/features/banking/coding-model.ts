import type { BankLineCodingLine, BankLineCodingRequest } from './api'

/** The categories a user codes a line to (r2a 2.7); the API refuses them in a FINANCE_OPS entity. */
export const CODING_CATEGORIES = ['CODED', 'CARD_SETTLEMENT', 'CASH_WITHDRAWAL'] as const
export type CodingCategory = (typeof CODING_CATEGORIES)[number]

/** Sum of net + VAT of the coding lines, in minor units. */
export function codedTotal(lines: readonly BankLineCodingLine[]): number {
  return lines.reduce((sum, l) => sum + (l.netMinor ?? 0) + (l.vatMinor ?? 0), 0)
}

/**
 * Why the coding cannot be sent yet, or null. CODED lines must add up to the absolute bank amount (the server answers
 * 422 `coding_not_balanced` otherwise); the transfer categories need their counter money account.
 */
export function codingProblem(request: BankLineCodingRequest, amountMinor: number): string | null {
  switch (request.category) {
    case 'CODED': {
      const lines = request.lines ?? []
      if (lines.length === 0 || lines.some((l) => !l.accountId)) return 'account'
      return codedTotal(lines) === Math.abs(amountMinor) ? null : 'balance'
    }
    case 'CARD_SETTLEMENT':
      return request.cardMoneyAccountId ? null : 'card'
    case 'CASH_WITHDRAWAL':
      return request.cashMoneyAccountId ? null : 'cash'
    default:
      return 'category'
  }
}
