import { queryOptions } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { apiGetWithVersion, apiPut } from '@/lib/api'
import { pagedQuery } from '@/lib/query'

/**
 * Providers and contracts API (SPEC 5.5a, docs/spec/settlement.md 7). Types are the generated OpenAPI schemas. A
 * contract is append-only: an edit is a new version sent with `If-Match: "<latest version>"`.
 */

type Schemas = components['schemas']

export type ProviderSummary = Schemas['ProviderSummary']
export type ProviderContractResponse = Schemas['ProviderContractResponse']
export type ContractTerms = Schemas['ContractTerms']
export type ContractVersionRequest = Schemas['ContractVersionRequest']
export type RateCardRow = Schemas['RateCardRow']
export type LiabilityRule = Schemas['LiabilityRule']
export type VersionRef = Schemas['VersionRef']
export type FeeType = RateCardRow['feeType']

export const providersKeys = {
  all: ['providers'] as const,
  list: ['providers', 'list'] as const,
  contract: (providerId: string, version: number | null) => ['providers', 'contract', providerId, version] as const,
}

export function providersQuery() {
  return pagedQuery<ProviderSummary>(providersKeys.list, '/api/providers', { size: 50 })
}

/** The contract in force today, or the given version; `latest` comes from the ETag when the body lacks it. */
export function contractQuery(providerId: string, version: number | null) {
  return queryOptions({
    queryKey: providersKeys.contract(providerId, version),
    queryFn: async ({ signal }) => {
      const { data, version: etag } = await apiGetWithVersion<ProviderContractResponse>(`/api/providers/${encodeURIComponent(providerId)}/contract`, {
        signal,
        query: { version: version ?? undefined },
      })
      const fromEtag = etag !== undefined && /^\d+$/.test(etag) ? Number(etag) : undefined
      return { ...data, latestVersion: data.latestVersion ?? fromEtag ?? data.version }
    },
  })
}

export const providersApi = {
  createVersion: (providerId: string, latestVersion: number, request: ContractVersionRequest) =>
    apiPut<ProviderContractResponse>(`/api/providers/${encodeURIComponent(providerId)}/contract`, request, { ifMatch: latestVersion }),
}
