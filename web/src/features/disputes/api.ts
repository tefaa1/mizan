import { queryOptions } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { apiGet, apiGetWithVersion, apiPost, type QueryParams } from '@/lib/api'
import { cursorQuery, pagedQuery } from '@/lib/query'

/**
 * Disputes API (SPEC 5.7, docs/spec/disputes.md 10). Types are the generated OpenAPI schemas; this file only names
 * them, builds query keys and wraps the calls. Every command on an existing claim or exception sends If-Match with the
 * aggregate's version; recoveries also send an Idempotency-Key created once per user intent.
 */

type Schemas = components['schemas']

export type ExceptionDto = Schemas['ExceptionDto']
export type ClaimDto = Schemas['ClaimDto']
export type ClaimLineDto = Schemas['ClaimLineDto']
export type ClaimSummaryDto = Schemas['ClaimSummaryDto']
export type RecoveryDto = Schemas['RecoveryDto']
export type RecoveryAllocationDto = Schemas['RecoveryAllocationDto']
export type CreateClaimRequest = Schemas['CreateClaimRequest']
export type RecordRecoveryRequest = Schemas['RecordRecoveryRequest']
export type AcknowledgeClaimRequest = Schemas['AcknowledgeClaimRequest']
export type AllocationInput = Schemas['AllocationInput']
export type CurrentEntityDto = Schemas['CurrentEntityDto']
export type ProviderContractResponse = Schemas['ProviderContractResponse']

export type ExceptionType = NonNullable<ExceptionDto['type']>
export type ExceptionState = NonNullable<ExceptionDto['state']>
export type ClaimState = NonNullable<ClaimDto['state']>
export type LineDecision = NonNullable<ClaimLineDto['decision']>
export type RecoveryKind = RecordRecoveryRequest['kind']
export type RecoveryState = NonNullable<RecoveryDto['state']>
export type EvidenceDigits = NonNullable<ClaimDto['digits']>

/** Filters of `GET /api/exceptions` (all optional; arrays repeat the parameter). */
export type ExceptionFilters = {
  state?: readonly ExceptionState[]
  type?: readonly ExceptionType[]
  providerPartyId?: string
  awb?: string
  expiringWithinBusinessDays?: number
}

export const disputesKeys = {
  all: ['disputes'] as const,
  exceptions: (filters: ExceptionFilters) => ['disputes', 'exceptions', filters] as const,
  claims: (filters: QueryParams) => ['disputes', 'claims', filters] as const,
  claim: (id: string) => ['disputes', 'claim', id] as const,
  evidenceCsv: (id: string) => ['disputes', 'claim', id, 'evidence-csv'] as const,
  contract: (providerId: string) => ['disputes', 'contract', providerId] as const,
  entity: ['disputes', 'entity'] as const,
}

export function exceptionsQuery(filters: ExceptionFilters) {
  const query: QueryParams = {
    state: filters.state,
    type: filters.type,
    providerPartyId: filters.providerPartyId,
    awb: filters.awb,
    expiringWithinBusinessDays: filters.expiringWithinBusinessDays,
    limit: 100,
  }
  return cursorQuery<ExceptionDto>(disputesKeys.exceptions(filters), '/api/exceptions', { query })
}

export function claimsQuery(filters: QueryParams = {}) {
  return pagedQuery<ClaimSummaryDto>(disputesKeys.claims(filters), '/api/claims', { query: filters, size: 50 })
}

/** A claim with its lines and recoveries. The version for If-Match comes from the body, else from the ETag. */
export function claimQuery(id: string) {
  return queryOptions({
    queryKey: disputesKeys.claim(id),
    queryFn: async ({ signal }) => {
      const { data, version } = await apiGetWithVersion<ClaimDto>(`/api/claims/${encodeURIComponent(id)}`, { signal })
      return { ...data, version: data.version ?? (version !== undefined && /^\d+$/.test(version) ? Number(version) : undefined) }
    },
  })
}

/** The evidence CSV as text (a preview for a DRAFT, the stored document once submitted). */
export function evidenceCsvQuery(id: string) {
  return queryOptions({
    queryKey: disputesKeys.evidenceCsv(id),
    queryFn: ({ signal }) =>
      apiGet<string>(evidenceCsvPath(id), { signal, headers: { Accept: 'text/csv, application/problem+json' } }).then((body) =>
        typeof body === 'string' ? body : '',
      ),
    staleTime: 60_000,
  })
}

/** Contract terms of a provider (liability rules and claim windows of the clause shown in the evidence pack). */
export function providerContractQuery(providerId: string) {
  return queryOptions({
    queryKey: disputesKeys.contract(providerId),
    queryFn: ({ signal }) => apiGet<ProviderContractResponse>(`/api/providers/${encodeURIComponent(providerId)}/contract`, { signal }),
    staleTime: 5 * 60_000,
    retry: false,
  })
}

/** The current legal entity (issuer block of the evidence pack). */
export const currentEntityQuery = queryOptions({
  queryKey: disputesKeys.entity,
  queryFn: ({ signal }) => apiGet<CurrentEntityDto>('/api/entities/current', { signal }),
  staleTime: 10 * 60_000,
  retry: false,
})

export function evidenceCsvPath(claimId: string): string {
  return `/api/claims/${encodeURIComponent(claimId)}/evidence.csv`
}

export function evidencePackApiPath(claimId: string, digits?: EvidenceDigits): string {
  const base = `/api/claims/${encodeURIComponent(claimId)}/evidence-pack`
  return digits ? `${base}?digits=${digits}` : base
}

export function claimPath(claimId: string): string {
  return `/app/claims/${encodeURIComponent(claimId)}`
}

export function evidencePagePath(claimId: string): string {
  return `/app/claims/${encodeURIComponent(claimId)}/evidence`
}

// ---------------------------------------------------------------------------------------------------------
// Commands

export const disputesApi = {
  createClaim: (request: CreateClaimRequest) => apiPost<ClaimDto>('/api/claims', request),

  submitClaim: (id: string, version: number, digits: EvidenceDigits) =>
    apiPost<ClaimDto>(`/api/claims/${encodeURIComponent(id)}/submit`, { digits }, { ifMatch: version }),

  acknowledgeClaim: (id: string, version: number, request: AcknowledgeClaimRequest) =>
    apiPost<ClaimDto>(`/api/claims/${encodeURIComponent(id)}/acknowledge`, request, { ifMatch: version }),

  /** The contract answers the claim (some builds answer the recovery): callers refetch the claim either way. */
  recordRecovery: (id: string, version: number, request: RecordRecoveryRequest, idempotencyKey: string) =>
    apiPost<unknown>(`/api/claims/${encodeURIComponent(id)}/recoveries`, request, { ifMatch: version, idempotencyKey }),

  acceptRejection: (id: string, version: number, exceptionId: string, note?: string) =>
    apiPost<ClaimDto>(
      `/api/claims/${encodeURIComponent(id)}/lines/${encodeURIComponent(exceptionId)}/accept-rejection`,
      note ? { note } : {},
      { ifMatch: version },
    ),

  dismissException: (id: string, version: number, reason: string) =>
    apiPost<ExceptionDto>(`/api/exceptions/${encodeURIComponent(id)}/dismiss`, { reason }, { ifMatch: version }),

  requestWriteOff: (id: string, version: number, reason: string) =>
    apiPost<ExceptionDto>(`/api/exceptions/${encodeURIComponent(id)}/write-off-request`, { reason }, { ifMatch: version }),
}
