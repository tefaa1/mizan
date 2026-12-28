import { queryOptions } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import type {
  CashAtCourierAging,
  Cockpit,
  ReconciliationStatus,
  ShipmentDrillFilter,
  StatementOfAccount,
  WaterfallReport,
} from '@/features/reports/api-types'
import { apiGet, asPage, type PageResponse, type QueryParams } from '@/lib/api'
import { apiQuery, cursorQuery } from '@/lib/query'

/**
 * Queries of the reporting lane (cockpit, reports hub, exports). Keys start with the feature, so the shell's
 * clock-change refresh (every screen query) covers them.
 */

export type ProviderSummary = components['schemas']['ProviderSummary']
export type FiscalPeriod = components['schemas']['FiscalPeriodDto']
export type ShipmentSummary = components['schemas']['ShipmentSummary']
export type CurrentEntity = components['schemas']['CurrentEntityDto']

/** The shipments behind a waterfall band: the band's filter plus the period's pickup dates. */
export type DrillQuery = ShipmentDrillFilter & { from?: string | null; to?: string | null }

export const reportKeys = {
  all: ['reports'] as const,
  cockpit: ['cockpit', 'summary'] as const,
  waterfall: (period: string | null) => ['reports', 'waterfall', period ?? 'to-date'] as const,
  aging: ['reports', 'cash-at-courier-aging'] as const,
  statementOfAccount: (partyId: string, from: string | null, to: string | null) =>
    ['reports', 'statement-of-account', partyId, from ?? '', to ?? ''] as const,
  reconciliation: ['reports', 'reconciliation-status'] as const,
  providers: ['reports', 'providers'] as const,
  periods: ['reports', 'periods'] as const,
  entity: ['reports', 'entity'] as const,
  drill: (query: DrillQuery) => ['reports', 'drill', query] as const,
}

/** GET /api/cockpit: the tiles, exactly as the API computes them (the tour compares them with the reports). */
export const cockpitQuery = apiQuery<Cockpit>(reportKeys.cockpit, '/api/cockpit')

/** GET /api/reports/waterfall; no period means the API's to-date waterfall (the cockpit's gap tile reads it too). */
export function waterfallQuery(period: string | null) {
  return apiQuery<WaterfallReport>(reportKeys.waterfall(period), '/api/reports/waterfall', { query: { period } })
}

export const agingQuery = apiQuery<CashAtCourierAging>(reportKeys.aging, '/api/reports/cash-at-courier-aging')

export function statementOfAccountQuery(partyId: string, from: string | null, to: string | null) {
  return apiQuery<StatementOfAccount>(reportKeys.statementOfAccount(partyId, from, to), '/api/reports/statement-of-account', {
    query: { partyId, from, to },
  })
}

export const reconciliationStatusQuery = apiQuery<ReconciliationStatus>(reportKeys.reconciliation, '/api/reports/reconciliation-status')

/** GET /api/providers (settlement:read): the couriers and aggregators a statement of account can be run for. */
export const providersQuery = queryOptions({
  queryKey: reportKeys.providers,
  queryFn: async ({ signal }) =>
    asPage(await apiGet<PageResponse<ProviderSummary> | ProviderSummary[]>('/api/providers', { query: { size: 100 }, signal })).items,
  staleTime: 5 * 60_000,
})

/** GET /api/periods (ledger:read), newest first. */
export const periodsQuery = queryOptions({
  queryKey: reportKeys.periods,
  queryFn: async ({ signal }) =>
    asPage(await apiGet<PageResponse<FiscalPeriod> | FiscalPeriod[]>('/api/periods', { query: { size: 60 }, signal })).items,
  staleTime: 60_000,
})

/** GET /api/entities/current: entity names, mode (Finance-ops or Books), cut-over and business date. */
export const currentEntityQuery = queryOptions({
  queryKey: reportKeys.entity,
  queryFn: ({ signal }) => apiGet<CurrentEntity>('/api/entities/current', { signal }),
  staleTime: 5 * 60_000,
})

/** GET /api/shipments with a band's filter (commerce:read), keyset pages. */
export function drillShipmentsQuery(query: DrillQuery) {
  const params: QueryParams = {
    kind: query.kind,
    moneyState: query.moneyState,
    status: query.status,
    providerPartyId: query.providerPartyId,
    from: query.from,
    to: query.to,
    limit: 50,
  }
  return cursorQuery<ShipmentSummary>(reportKeys.drill(query), '/api/shipments', { query: params })
}
