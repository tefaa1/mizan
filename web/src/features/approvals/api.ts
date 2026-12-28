import { type QueryClient, useMutation, useQueryClient } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { api, apiGetWithVersion, type QueryParams, withStepUp } from '@/lib/api'
import { apiQuery, pagedQuery } from '@/lib/query'

/** GET /api/approval-requests item and GET /api/approval-requests/{id} (platform.md section 11). */
export type ApprovalRequest = components['schemas']['ApprovalRequestDto']
export type ApprovalDecisionRecord = components['schemas']['DecisionDto']
export type ApprovalState = NonNullable<ApprovalRequest['state']>
export type Decision = components['schemas']['ApprovalDecisionRequest']['decision']

/** Subject types of R1 (`ApprovalSubjectTypes`); unknown ones still render, with their code humanized. */
export const SUBJECT_TYPES = ['GO_LIVE', 'MATCH', 'WRITE_OFF', 'SPOT_CHECK', 'STATEMENT_REVISION', 'ROLE_GRANT', 'LUMP_SUM_ALLOCATION'] as const
export type SubjectType = (typeof SUBJECT_TYPES)[number]

export function isSubjectType(value: string | null | undefined): value is SubjectType {
  return !!value && (SUBJECT_TYPES as readonly string[]).includes(value)
}

/** Inbox views: "mine" is the server's `mine=true` (PENDING requests I may decide now); the others filter by state. */
export const INBOX_VIEWS = ['mine', 'pending', 'approved', 'rejected', 'cancelled'] as const
export type InboxView = (typeof INBOX_VIEWS)[number]

export function isInboxView(value: string | null | undefined): value is InboxView {
  return !!value && (INBOX_VIEWS as readonly string[]).includes(value)
}

export function inboxQueryParams(view: InboxView, subjectType: string | null): QueryParams {
  const query: QueryParams = view === 'mine' ? { mine: true } : { state: view.toUpperCase() }
  if (subjectType) query.subjectType = subjectType
  return query
}

export const approvalKeys = {
  all: ['approvals'] as const,
  list: (query: QueryParams) => ['approvals', 'list', query] as const,
  detail: (id: string) => ['approvals', 'detail', id] as const,
}

/** Newest first, 50 per page ("Load more"). */
export function approvalListQuery(query: QueryParams) {
  return pagedQuery<ApprovalRequest>(approvalKeys.list(query), '/api/approval-requests', { query, size: 50 })
}

export function approvalQuery(id: string) {
  return apiQuery<ApprovalRequest>(approvalKeys.detail(id), `/api/approval-requests/${encodeURIComponent(id)}`)
}

export type DecideInput = { request: ApprovalRequest; decision: NonNullable<Decision>; reason?: string }

/**
 * POST /api/approval-requests/{id}/decisions with If-Match = the request's version (428 without it, 412
 * `stale_version` when someone decided first). A list row always carries `version`; if not, the ETag is read first.
 */
export async function decideApproval({ request, decision, reason }: DecideInput): Promise<ApprovalRequest> {
  const id = request.id
  if (!id) throw new Error('An approval request without an id cannot be decided.')
  const path = `/api/approval-requests/${encodeURIComponent(id)}`
  const version = request.version ?? (await apiGetWithVersion<ApprovalRequest>(path)).version
  const text = reason?.trim()
  return api.post<ApprovalRequest>(`${path}/decisions`, text ? { decision, reason: text } : { decision }, { ifMatch: version })
}

/** Everything a decision can change: the inbox, the request, and the screens whose state follows an approval. */
export function invalidateAfterDecision(queryClient: QueryClient): Promise<unknown> {
  return Promise.all([
    queryClient.invalidateQueries({ queryKey: approvalKeys.all }),
    queryClient.invalidateQueries({ queryKey: ['golive'] }),
    queryClient.invalidateQueries({ queryKey: ['users'] }),
  ])
}

/** The decision mutation; callers render errors themselves (412 reloads, 409 explains). */
export function useDecideApproval() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (input: DecideInput) => withStepUp(() => decideApproval(input)),
    meta: { silentError: true },
    onSettled: () => invalidateAfterDecision(queryClient),
  })
}

/** Next level to decide: `nextLevel.level` when sent, else levels approved so far + 1. */
export function nextLevelOf(request: ApprovalRequest): number {
  return request.nextLevel?.level ?? (request.currentLevel ?? 0) + 1
}
