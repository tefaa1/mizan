import type { components } from '@/api/schema'
import { apiQuery } from '@/lib/query'

/**
 * GET /api/reports/providers (r2a RP1). The generated type has `rows` as maps; the members of each view are typed here
 * (the backend fills them with these camelCase keys; `totals` and `lines` are R2 additions awaiting the regenerated
 * openapi.json).
 */
export type ProviderReport = components['schemas']['ProviderReport'] & {
  totals?: Record<string, number> | null
  lines?: TieoutDifference[] | null
}

export type Ratio = { k: number; n: number }

export type ScorecardRow = {
  providerPartyId: string
  providerCode: string
  period: string
  parcelsShipped: number
  parcelsDelivered: number
  parcelsReturned: number
  rto: Ratio
  feesMinor: number
  feePerParcelMinor: number
  overcharged: Ratio
  p50LagBusinessDays: number | null
  p90LagBusinessDays: number | null
  lagSampleSize: number
  claimableMinor: number
  recoveredMinor: number
  currency: string
}

export type LeakageRow = {
  providerPartyId: string
  providerCode: string
  period: string
  exceptionCount: number
  exposureMinor: number
  claimableMinor: number
  claimedMinor: number
  expiredMinor: number
  recoveredMinor: number
  writtenOffMinor: number
  currency: string
}

export type TieoutDifference = {
  statementId: string
  providerCode: string
  awb: string | null
  shipmentId: string | null
  orderNumber: string | null
  reportedMinor: number
  bookMinor: number
  differenceMinor: number
  reason: 'MISSING_IN_REPORT' | 'MISSING_IN_BOOKS' | 'AMOUNT'
  kind: 'MISSING_IN_REPORT' | 'MISSING_IN_BOOKS' | 'AMOUNT'
}

export type TieoutRow = {
  statementId: string
  providerPartyId: string
  providerCode: string
  asOfDate: string
  reportedMinor: number
  bookMinor: number
  differenceMinor: number
  toleranceMinor: number
  flagged: boolean
  awbDifferences: number
  currency: string
  differences: TieoutDifference[]
}

export type ProviderView = 'SCORECARD' | 'LEAKAGE' | 'BALANCE_TIEOUT'

export function providerReportQuery(view: ProviderView) {
  return apiQuery<ProviderReport>(['scorecards', view], '/api/reports/providers', { query: { view } })
}

/** The rows of a view, typed by the caller. */
export function rowsOf<T>(report: ProviderReport | undefined): T[] {
  return (report?.rows ?? []) as unknown as T[]
}

export function ratioLabel(ratio: Ratio | undefined): string {
  if (!ratio) return '—'
  return `${ratio.k}/${ratio.n}`
}

export function sumBy<T>(rows: readonly T[], pick: (row: T) => number): number {
  return rows.reduce((total, row) => total + pick(row), 0)
}
