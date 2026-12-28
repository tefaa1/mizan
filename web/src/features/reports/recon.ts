import type { ReconciliationStatusRow } from '@/features/reports/api-types'
import { formatPercent, t, tOr } from '@/i18n'
import { humanize } from '@/lib/format'

export type ReconRow = ReconciliationStatusRow & { id: string; level: 'strategy' | 'source' | 'total' }

export function strategyLabel(strategy: string): string {
  return tOr(`reports.strategy.${strategy}`, humanize(strategy))
}

/** The k/n text and the rate (null when n is 0). */
export function matchRate(row: Pick<ReconciliationStatusRow, 'matchedCount' | 'lineCount'>): { ratio: string; rate: string | null } {
  return {
    ratio: t('reports.recon.ratio', { k: row.matchedCount, n: row.lineCount }),
    rate: row.lineCount > 0 ? formatPercent(row.matchedCount / row.lineCount) : null,
  }
}

/**
 * Orders the GROUPING SETS rows for reading: per source, its strategies then its subtotal; the grand total last. Rows
 * keep the API's figures; nothing is summed here.
 */
export function orderRows(rows: readonly ReconciliationStatusRow[]): ReconRow[] {
  const total = rows.filter((row) => row.source === null)
  const sources = [...new Set(rows.filter((row) => row.source !== null).map((row) => row.source as string))]
  const ordered: ReconRow[] = []
  for (const source of sources) {
    for (const row of rows.filter((candidate) => candidate.source === source && candidate.strategy !== null)) {
      ordered.push({ ...row, id: `${source}:${row.strategy}`, level: 'strategy' })
    }
    for (const row of rows.filter((candidate) => candidate.source === source && candidate.strategy === null)) {
      ordered.push({ ...row, id: `${source}:all`, level: 'source' })
    }
  }
  for (const row of total) ordered.push({ ...row, id: 'all:all', level: 'total' })
  return ordered
}
