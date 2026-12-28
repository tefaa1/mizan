import { useQuery } from '@tanstack/react-query'
import { type FiscalPeriod, periodsQuery } from '@/features/reports/api'
import { monthLabel } from '@/features/reports/period'
import { humanize } from '@/lib/format'

export type PeriodOption = { code: string; label: string; status: string | undefined; kind: string | undefined }

/** Periods newest first, as options for a period picker (the opening period last, under its own name). */
export function toPeriodOptions(periods: readonly FiscalPeriod[]): PeriodOption[] {
  return periods
    .filter((period): period is FiscalPeriod & { code: string } => typeof period.code === 'string' && period.code !== '')
    .toSorted((a, b) => {
      if (a.kind === 'OPENING' && b.kind !== 'OPENING') return 1
      if (b.kind === 'OPENING' && a.kind !== 'OPENING') return -1
      return (b.startDate ?? b.code).localeCompare(a.startDate ?? a.code)
    })
    .map((period) => ({
      code: period.code,
      label: period.kind === 'OPENING' ? humanize(period.code) : monthLabel(period.code),
      status: period.status,
      kind: period.kind,
    }))
}

/** GET /api/periods as picker options; empty while loading or when the session cannot read periods. */
export function usePeriodOptions(enabled = true) {
  const query = useQuery({ ...periodsQuery, enabled })
  return { options: query.data ? toPeriodOptions(query.data) : [], query }
}
