import type { components } from '@/api/schema'
import { apiPost, apiPut, newIdempotencyKey } from '@/lib/api'
import { apiQuery } from '@/lib/query'

/** Payables API (r2a 6.5 B1-B13). Types are the generated OpenAPI schemas; commands send If-Match with the version. */
type Schemas = components['schemas']

export type BillSummary = Schemas['BillSummary']
export type PaymentRunSummary = Schemas['PaymentRunSummary']
export type PaymentRunDetail = Schemas['PaymentRunDetail']
export type PaymentSummary = Schemas['PaymentSummary']
export type PaymentRunUpsertRequest = Schemas['PaymentRunUpsertRequest']
export type Page<T> = { items?: T[]; page?: number; size?: number; total?: number }

export const payablesKeys = {
  bills: (state: string | null) => ['payables', 'bills', state ?? 'all'] as const,
  runs: ['payables', 'runs'] as const,
  run: (id: string) => ['payables', 'run', id] as const,
}

export function billsQuery(state: string | null) {
  return apiQuery<Page<BillSummary>>(payablesKeys.bills(state), '/api/bills', { query: { state, size: 200 } })
}

export const runsQuery = apiQuery<Page<PaymentRunSummary>>(payablesKeys.runs, '/api/payment-runs', { query: { size: 50 } })

export function runQuery(id: string) {
  return apiQuery<PaymentRunDetail>(payablesKeys.run(id), `/api/payment-runs/${id}`)
}

/** B7: proposes a new run (If-None-Match: *), the id is created here. */
export function proposeRun(body: PaymentRunUpsertRequest): Promise<PaymentRunDetail> {
  return apiPut<PaymentRunDetail>(`/api/payment-runs/${crypto.randomUUID()}`, body, { headers: { 'If-None-Match': '*' } })
}

export type RunTarget = 'SUBMITTED' | 'FILE_GENERATED' | 'RELEASED' | 'CANCELLED'

/** B8: moves a run; RELEASED states the hash of the file the releaser saw. */
export function transitionRun(run: PaymentRunDetail, to: RunTarget, reason?: string): Promise<PaymentRunDetail> {
  return apiPost<PaymentRunDetail>(
    `/api/payment-runs/${run.id}/transitions`,
    { to, fileSha256: to === 'RELEASED' ? run.currentFileSha256 : undefined, reason },
    { ifMatch: run.version ?? 0, idempotencyKey: newIdempotencyKey() },
  )
}

/** The next transition a role may take from a run state (null = none from this screen). */
export function nextRunStep(state: string | undefined): RunTarget | null {
  switch (state) {
    case 'DRAFT':
      return 'SUBMITTED'
    case 'APPROVED':
      return 'FILE_GENERATED'
    case 'FILE_GENERATED':
      return 'RELEASED'
    default:
      return null
  }
}

export function runStepPermission(step: RunTarget): string {
  return step === 'SUBMITTED' ? 'runs:prepare' : 'payments:release'
}

export type BillDetail = Schemas['BillDetail']
export type ApprovalRequest = Schemas['ApprovalRequestDto']
export type MoneyAccountRow = { id: string; code: string; kind: string; name?: string; currency?: string }
export type PartyRow = { id: string; code: string; nameEn?: string; name?: string }

export const billKeys = {
  detail: (id: string) => ['payables', 'bill', id] as const,
}

export function billQuery(id: string) {
  return apiQuery<BillDetail>(billKeys.detail(id), `/api/bills/${id}`)
}

export function approvalOfQuery(id: string | undefined) {
  return { ...apiQuery<ApprovalRequest>(['payables', 'approval', id ?? 'none'], `/api/approval-requests/${id}`), enabled: !!id }
}

export const moneyAccountsQuery = apiQuery<Page<MoneyAccountRow>>(['payables', 'money-accounts'], '/api/money-accounts', { query: { size: 200 } })
export const partiesQuery = apiQuery<Page<PartyRow>>(['payables', 'parties'], '/api/parties', { query: { size: 200 } })

/** E-invoice sync of received documents (the window starts where the last sync ended). */
export function syncReceived(): Promise<{ jobId?: string }> {
  return apiPost<{ jobId?: string }>('/api/e-invoices', { action: 'SYNC', direction: 'RECEIVED' }, { idempotencyKey: newIdempotencyKey() })
}

/** B4: moves a bill (SUBMITTED, VOIDED...). */
export function transitionBill(bill: BillDetail, to: string): Promise<BillDetail> {
  return apiPost<BillDetail>(`/api/bills/${bill.id}/transitions`, { to }, { ifMatch: bill.version ?? 0, idempotencyKey: newIdempotencyKey() })
}

/** Approves the next level of an approval request. */
export function approve(request: ApprovalRequest, evidence?: Record<string, unknown>): Promise<ApprovalRequest> {
  return apiPost<ApprovalRequest>(`/api/approval-requests/${request.id}/decisions`, evidence ? { decision: 'APPROVE', evidence } : { decision: 'APPROVE' }, {
    ifMatch: request.version ?? 0,
  })
}

export const qualify = (value: string) => value.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '')

export function rowsOf<T>(data: { items?: T[] } | T[] | undefined): T[] {
  if (!data) return []
  return Array.isArray(data) ? data : (data.items ?? [])
}
