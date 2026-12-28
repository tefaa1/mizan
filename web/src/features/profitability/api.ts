import { queryOptions } from '@tanstack/react-query'
import { apiGet } from '@/lib/api'
import { type MarginFilters, type MarginReport, marginQueryParams, type OrderMarginDetail } from './model'

/** Profitability API (r2c 6.2 E3, E4). Types are the generated OpenAPI schemas (see ./model). */
export const profitabilityKeys = {
  all: ['profitability'] as const,
  margins: (filters: MarginFilters) => ['profitability', 'margins', filters] as const,
  order: (orderKey: string) => ['profitability', 'order', orderKey] as const,
}

export function marginsQuery(filters: MarginFilters) {
  return queryOptions({
    queryKey: profitabilityKeys.margins(filters),
    queryFn: ({ signal }) => apiGet<MarginReport>('/api/profitability/margins', { query: marginQueryParams(filters), signal }),
  })
}

export function orderMarginQuery(orderKey: string) {
  return queryOptions({
    queryKey: profitabilityKeys.order(orderKey),
    queryFn: ({ signal }) => apiGet<OrderMarginDetail>(`/api/profitability/orders/${encodeURIComponent(orderKey)}`, { signal }),
    enabled: orderKey !== '',
  })
}
