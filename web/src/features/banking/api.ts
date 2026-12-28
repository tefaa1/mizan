import { queryOptions } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { apiGet, apiPost, apiPut, newIdempotencyKey, type QueryParams } from '@/lib/api'
import { cursorQuery, pagedQuery } from '@/lib/query'

/**
 * Banking API (SPEC 5.6, docs/spec/banking.md 11). Types are the generated OpenAPI schemas; this file only names
 * them, builds query keys and wraps the calls. Claim, release and activate send If-Match with the aggregate's version;
 * approve and reject go through the platform's approval request (If-Match on the request version).
 */

type Schemas = components['schemas']

/** The latest AI result of a bank line (r3.md 5.6): the generated type, with the members the server always writes. */
export type AiSuggestion = Omit<Schemas['BankLineAiSuggestionDto'], 'correlationId' | 'state' | 'evidence' | 'explanation'> & {
  correlationId: string
  state: NonNullable<Schemas['BankLineAiSuggestionDto']['state']>
  evidence?: (Schemas['Quote'] & Required<Pick<Schemas['Quote'], 'source' | 'quote' | 'start' | 'end'>>)[]
  explanation?: Required<Omit<Schemas['Explanation'], 'items'>> & {
    items: (Schemas['Item'] & Required<Pick<Schemas['Item'], 'statementRef' | 'openMinor'>>)[]
  }
}

export type BankLineDto = Omit<Schemas['BankLineDto'], 'aiSuggestion'> & { aiSuggestion?: AiSuggestion }
export type MatchGroupDto = Schemas['MatchGroupDto'] & { aiCorrelationId?: string | null }
export type MatchGroupSummaryDto = Schemas['MatchGroupSummaryDto']
export type MatchAllocationDto = Schemas['MatchAllocationDto']
export type MatchAlternativeDto = Schemas['MatchAlternativeDto']
export type MatchCandidatesResponse = Schemas['MatchCandidatesResponse']
export type MatchCandidateDto = Schemas['MatchCandidateDto']
export type ProposeMatchRequest = Schemas['ProposeMatchRequest']
export type MatchAllocationRequest = Schemas['MatchAllocationRequest']
export type MoneyAccountDto = Schemas['MoneyAccountDto']
export type BankRuleDto = Schemas['BankRuleDto']
export type CreateBankRuleRequest = Schemas['CreateBankRuleRequest']
export type ReconciliationStatementDto = Schemas['ReconciliationStatementDto']
export type ReconciliationBankItemDto = Schemas['ReconciliationBankItemDto']
export type ReconciliationBookItemDto = Schemas['ReconciliationBookItemDto']
export type ApprovalRequestDto = Schemas['ApprovalRequestDto']
export type BusinessEventDto = Schemas['BusinessEventDto']
export type MoneyAccountDetail = Schemas['MoneyAccountDetail']
export type MoneyAccountUpsertRequest = Schemas['MoneyAccountUpsertRequest']
export type BankLineCodingRequest = Schemas['BankLineCodingRequest']
export type BankLineCodingLine = Schemas['BankLineCodingLine']
export type BankLineCodingResult = Schemas['BankLineCodingResult']

export type BankLineState = NonNullable<BankLineDto['state']>
export type MatchGroupState = NonNullable<MatchGroupDto['state']>
export type MatchStrategy = NonNullable<MatchGroupDto['strategy']>
export type BankRuleState = NonNullable<BankRuleDto['state']>
export type BankCategory = NonNullable<BankRuleDto['category']>
export type RuleDirection = NonNullable<BankRuleDto['direction']>

/** Filters of `GET /api/bank-lines` (all optional; `state` repeats the parameter). */
export type BankLineFilters = {
  moneyAccountId?: string
  state?: readonly BankLineState[]
  /** Unmatched lines and lines of an ambiguous proposal. */
  leftover?: boolean
  q?: string
}

export const bankingKeys = {
  all: ['banking'] as const,
  lines: (filters: BankLineFilters) => ['banking', 'bank-lines', filters] as const,
  candidates: (lineId: string) => ['banking', 'candidates', lineId] as const,
  group: (id: string) => ['banking', 'match-group', id] as const,
  groupEvent: (id: string) => ['banking', 'match-group', id, 'event'] as const,
  accounts: ['banking', 'money-accounts'] as const,
  rules: ['banking', 'bank-rules'] as const,
  reconciliation: (accountId: string, asOf: string) => ['banking', 'reconciliation', accountId, asOf] as const,
}

export function bankLinesQuery(filters: BankLineFilters) {
  const query: QueryParams = {
    moneyAccountId: filters.moneyAccountId,
    state: filters.state,
    leftover: filters.leftover || undefined,
    q: filters.q?.trim() ? filters.q.trim() : undefined,
    limit: 100,
  }
  return cursorQuery<BankLineDto>(bankingKeys.lines(filters), '/api/bank-lines', { query })
}

/** The approval request of a proposal: carries the maker's name, which a checker cannot read from /api/users. */
export function approvalRequestQuery(id: string) {
  return queryOptions({
    queryKey: ['banking', 'approval-request', id] as const,
    queryFn: ({ signal }) => apiGet<ApprovalRequestDto>(`/api/approval-requests/${encodeURIComponent(id)}`, { signal }),
    staleTime: 60_000,
    retry: false,
    meta: { silentError: true },
  })
}

export function candidatesQuery(lineId: string) {
  return queryOptions({
    queryKey: bankingKeys.candidates(lineId),
    queryFn: ({ signal }) =>
      apiGet<MatchCandidatesResponse>(`/api/bank-lines/${encodeURIComponent(lineId)}/candidates`, { signal, query: { limit: 20 } }),
  })
}

export function matchGroupQuery(id: string) {
  return queryOptions({
    queryKey: bankingKeys.group(id),
    queryFn: ({ signal }) => apiGet<MatchGroupDto>(`/api/match-groups/${encodeURIComponent(id)}`, { signal }),
  })
}

/** The `BankLineMatched:{groupId}` business event: its journal is the clearing journal of an approved match. */
export function matchEventQuery(groupId: string) {
  return queryOptions({
    queryKey: bankingKeys.groupEvent(groupId),
    queryFn: async ({ signal }) => {
      const page = await apiGet<{ items?: BusinessEventDto[] }>('/api/business-events', {
        signal,
        query: { sourceId: groupId, eventType: 'BankLineMatched', limit: 5 },
      })
      return (page.items ?? []).find((event) => event.eventKey === `BankLineMatched:${groupId}` || event.sourceId === groupId) ?? null
    },
    // The ledger posts asynchronously: poll until the journal exists.
    refetchInterval: (query) => (query.state.data?.journalId ? false : 2_000),
  })
}

export function moneyAccountsQuery() {
  return pagedQuery<MoneyAccountDto>(bankingKeys.accounts, '/api/money-accounts', { size: 50 })
}

/** Every money account in one list (an entity has a handful; the select boxes need all of them). */
export const allMoneyAccountsQuery = queryOptions({
  queryKey: [...bankingKeys.accounts, 'all'] as const,
  queryFn: async ({ signal }) => {
    const page = await apiGet<{ items?: MoneyAccountDto[] }>('/api/money-accounts', { signal, query: { page: 0, size: 200 } })
    return page.items ?? []
  },
  staleTime: 30_000,
})

export function bankRulesQuery() {
  return pagedQuery<BankRuleDto>(bankingKeys.rules, '/api/bank-rules', { size: 100 })
}

export function reconciliationQuery(moneyAccountId: string, asOf: string) {
  return queryOptions({
    queryKey: bankingKeys.reconciliation(moneyAccountId, asOf),
    queryFn: ({ signal }) =>
      apiGet<ReconciliationStatementDto>('/api/reconciliation-statement', {
        signal,
        query: { moneyAccountId, asOf: asOf || undefined },
      }),
  })
}

// ---------------------------------------------------------------------------------------------------------
// Commands

export const bankingApi = {
  propose: (request: ProposeMatchRequest) => apiPost<MatchGroupDto>('/api/match-groups', request),

  /** The oldest proposal waiting for a checker, leased to the caller; `undefined` (204) when the queue is empty. */
  claimNext: (moneyAccountId?: string, actorKind?: 'AI') =>
    apiPost<MatchGroupDto | undefined>('/api/match-groups/claim-next', undefined, { query: { moneyAccountId, actorKind } }),

  /** Queues one AI run over 1-25 leftovers (202); results arrive on the topics `ai-trace` and `matching`. */
  suggestMatches: (bankLineIds: string[]) =>
    apiPost<{ correlationId: string }>('/api/bank-lines/suggest-matches', { bankLineIds }, { idempotencyKey: newIdempotencyKey() }),

  claim: (id: string, version: number) => apiPost<MatchGroupDto>(`/api/match-groups/${encodeURIComponent(id)}/claim`, undefined, { ifMatch: version }),

  release: (id: string, version: number) =>
    apiPost<MatchGroupDto>(`/api/match-groups/${encodeURIComponent(id)}/release`, undefined, { ifMatch: version }),

  reverse: (id: string, version: number, reason: string) =>
    apiPost<MatchGroupDto>(`/api/match-groups/${encodeURIComponent(id)}/reverse`, { reason }, { ifMatch: version }),

  decide: (approvalRequestId: string, approvalVersion: number | undefined, decision: 'APPROVE' | 'REJECT', reason?: string) =>
    apiPost<ApprovalRequestDto>(
      `/api/approval-requests/${encodeURIComponent(approvalRequestId)}/decisions`,
      reason ? { decision, reason } : { decision },
      approvalVersion === undefined ? {} : { ifMatch: approvalVersion },
    ),

  createRule: (request: CreateBankRuleRequest) => apiPost<BankRuleDto>('/api/bank-rules', request),

  activateRule: (id: string, version: number) =>
    apiPost<BankRuleDto>(`/api/bank-rules/${encodeURIComponent(id)}/activate`, undefined, { ifMatch: version }),

  /** R2a: create (`If-None-Match: *`, no version) or update (If-Match) a money account, e.g. a cash box. */
  upsertAccount: (id: string, request: MoneyAccountUpsertRequest, version?: number) =>
    apiPut<MoneyAccountDetail>(`/api/money-accounts/${encodeURIComponent(id)}`, request,
      version === undefined ? { headers: { 'If-None-Match': '*' } } : { ifMatch: version }),

  /** R2a: code an UNMATCHED line (Books mode): CODED, CARD_SETTLEMENT or CASH_WITHDRAWAL. */
  codeLine: (bankLineId: string, request: BankLineCodingRequest) =>
    apiPost<BankLineCodingResult>(`/api/bank-lines/${encodeURIComponent(bankLineId)}/coding`, request, {
      idempotencyKey: newIdempotencyKey(),
    }),
}

export function journalPath(journalId: string): string {
  return `/app/journals/${encodeURIComponent(journalId)}`
}
