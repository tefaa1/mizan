import { apiQuery } from '@/lib/query'
import type { CashPosition, Forecast, ForecastWeek } from './api-types'

/** Queries of the treasury lane; keys start with the feature so the shell's clock refresh covers them. */
export const treasuryKeys = {
  cashPosition: ['treasury', 'cash-position'] as const,
  forecast: (runId: string | null) => ['treasury', 'forecast', runId ?? 'latest'] as const,
  scenario: (runId: string | null, provider: string, days: number) => ['treasury', 'forecast', runId ?? 'latest', 'scenario', provider, days] as const,
}

/** GET /api/treasury/cash-position (E1). */
export const cashPositionQuery = apiQuery<CashPosition>(treasuryKeys.cashPosition, '/api/treasury/cash-position')

/** GET /api/treasury/forecast (E2): a stored run, default the latest snapshot. */
export function forecastQuery(runId: string | null) {
  return apiQuery<Forecast>(treasuryKeys.forecast(runId), '/api/treasury/forecast', { query: { runId } })
}

/** E2 with the PROVIDER_DELAY scenario: base and varied weeks, computed live and never stored. */
export function scenarioQuery(runId: string | null, provider: string, days: number) {
  return apiQuery<Forecast>(treasuryKeys.scenario(runId, provider, days), '/api/treasury/forecast', {
    query: { runId, delayProviderPartyId: provider, delayBusinessDays: days },
  })
}

/** The P50 inflow of one provider in a week (0 when the provider has nothing that week). */
export function providerP50(week: ForecastWeek | undefined, providerPartyId: string): number {
  return week?.inflows.byProvider.find((p) => p.providerPartyId === providerPartyId)?.p50Minor ?? 0
}

/** Providers named anywhere in the weeks, sorted by code. */
export function providersOf(weeks: ForecastWeek[]): { id: string; code: string }[] {
  const seen = new Map<string, string>()
  for (const week of weeks) for (const p of week.inflows.byProvider) seen.set(p.providerPartyId, p.providerCode ?? p.providerPartyId)
  return [...seen.entries()].map(([id, code]) => ({ id, code })).sort((a, b) => a.code.localeCompare(b.code))
}

/** Outflow categories that occur in any week, sorted. */
export function outflowCategories(weeks: ForecastWeek[]): string[] {
  const set = new Set<string>()
  for (const week of weeks) for (const c of week.outflows.byCategory) set.add(c.category)
  return [...set].sort()
}

/** "2 Dec 2026" from an ISO date, without time-zone drift. */
export function shortDate(iso: string | null | undefined): string {
  if (!iso) return '—'
  return new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' }).format(new Date(`${iso}T00:00:00Z`))
}

/** Basis points as a percentage with one decimal ("15.0%"). */
export function percent(bp: number | null | undefined): string {
  return bp === null || bp === undefined ? '—' : `${(bp / 100).toFixed(1)}%`
}
