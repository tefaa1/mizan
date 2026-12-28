import type { ReconciliationBankItemDto, ReconciliationStatementDto } from './api'

export function reconciliationPath(moneyAccountId: string, asOf?: string): string {
  const params = new URLSearchParams()
  if (moneyAccountId) params.set('account', moneyAccountId)
  if (asOf) params.set('asOf', asOf)
  const query = params.toString()
  return query ? `/app/reconciliation?${query}` : '/app/reconciliation'
}

/** Outstanding bank lines grouped by type: the reason the API gives, else the line state ("UNMATCHED"). */
export function groupBankItems(items: readonly ReconciliationBankItemDto[]): { type: string; items: ReconciliationBankItemDto[]; totalMinor: number }[] {
  const groups = new Map<string, ReconciliationBankItemDto[]>()
  for (const item of items) {
    const type = item.reason || item.state || 'OTHER'
    groups.set(type, [...(groups.get(type) ?? []), item])
  }
  return [...groups.entries()].map(([type, list]) => ({ type, items: list, totalMinor: list.reduce((sum, item) => sum + (item.amountMinor ?? 0), 0) }))
}

/**
 * The statement's identity (docs/spec/banking.md 12): bank - bank not in book + book not in bank - book = unexplained.
 * Returns the adjusted bank balance and whether the API's unexplained difference agrees with its own figures.
 */
export function reconcile(statement: Pick<ReconciliationStatementDto, 'bankBalanceMinor' | 'bankNotInBookMinor' | 'bookNotInBankMinor' | 'bookBalanceMinor' | 'unexplainedDifferenceMinor'>) {
  const adjustedBankMinor = (statement.bankBalanceMinor ?? 0) - (statement.bankNotInBookMinor ?? 0) + (statement.bookNotInBankMinor ?? 0)
  const computedMinor = adjustedBankMinor - (statement.bookBalanceMinor ?? 0)
  return { adjustedBankMinor, computedMinor, consistent: computedMinor === (statement.unexplainedDifferenceMinor ?? computedMinor) }
}
