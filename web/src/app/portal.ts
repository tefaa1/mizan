import { queryOptions, useQuery } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { apiGet } from '@/lib/api'

/**
 * `GET /api/portal/me` (r2a Q1): the portal user's party, bank accounts and open balance. The portal shell reads it for
 * the header (party name); portal pages reuse the same query (`portalMeQuery`), so it is fetched once.
 */
export type PortalMe = components['schemas']['PortalMe']

export const portalMeQuery = queryOptions({
  queryKey: ['portal', 'me'] as const,
  queryFn: ({ signal }) => apiGet<PortalMe>('/api/portal/me', { signal }),
  staleTime: 60_000,
  retry: false,
})

export function usePortalMe() {
  return useQuery(portalMeQuery)
}
