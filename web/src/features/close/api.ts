import { queryOptions } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { apiGet, apiPost, newIdempotencyKey } from '@/lib/api'

/**
 * Close API (docs/spec/r2b.md 6.4 C1-C7). Types are the generated OpenAPI schemas. The contracts phase generated some
 * members as `JsonNode` (`unknown`); the shapes below narrow them to the backend records of lane CLS until the
 * integrator regenerates `schema.d.ts` (the narrowed shapes equal the regenerated ones).
 */

type Schemas = components['schemas']

export type Evidence = { kind: string; id: string; label?: string | null; amountMinor?: number | null }
export type LastCheck = { status: string; violations?: number | null; evidence?: Evidence[]; checkedAt?: string; checkedBy?: string | null }
export type Waiver = { approvalRequestId: string; reason?: string | null; state?: string | null }
export type CloseTask = Omit<Schemas['CloseTaskDto'], 'lastCheck'> & {
  lastCheck?: LastCheck | null
  data?: Record<string, unknown>
  waiver?: Waiver | null
  blockedReason?: string | null
  completedAt?: string | null
}
export type ChecklistPeriod = {
  id: string
  code: string
  start: string
  end: string
  status: PeriodStatus
  version: number
  isLatestClosed: boolean
  closeCount: number
  closedAt?: string | null
}
export type Blocker = { taskKey: string; state?: string | null; lastCheckStatus?: string | null }
export type Gate = { ready: boolean; blockers: Blocker[] }
export type Checklist = {
  period: ChecklistPeriod
  tasks: CloseTask[]
  readiness: { softClose: Gate; close: Gate }
  latePostings?: { count: number; amountMinor: number }
}
export type PeriodStatus = 'OPEN' | 'SOFT_CLOSED' | 'CLOSED' | 'REOPENED'
export type PeriodTransitionResult = Omit<Schemas['PeriodTransition'], 'balances'> & {
  balances?: { recomputed: boolean; accounts: number; debitMinor: number; creditMinor: number; frozenAt?: string } | null
}
export type ProcedureName = 'CHECKS' | 'ACCRUALS' | 'FX_REVALUATION' | 'INVENTORY_TRUE_UP'
export type ProcedureResult = Schemas['ProcedureResult']
export type FiscalPeriod = Schemas['FiscalPeriodDto']
export type RecurringJournalLine = { accountCode: string; accountName?: string | null; side: 'DEBIT' | 'CREDIT'; amountMinor: number; description?: string | null }
export type RecurringJournal = Omit<Schemas['RecurringJournalDto'], 'lines'> & { lines?: RecurringJournalLine[] }
export type RecurringJournalRequest = Schemas['RecurringJournalRequest']
export type JournalSummary = Schemas['JournalSummaryDto']
type Page<T> = { items?: T[]; page?: number; size?: number; total?: number }

export const closeKeys = {
  all: ['close'] as const,
  checklist: (periodId: string) => ['close', 'checklist', periodId] as const,
  periods: ['close', 'periods'] as const,
  recurring: ['close', 'recurring-journals'] as const,
  late: (periodId: string) => ['close', 'late-postings', periodId] as const,
}

export function checklistQuery(periodId: string) {
  return queryOptions({
    queryKey: closeKeys.checklist(periodId),
    queryFn: () => apiGet<Checklist>(`/api/periods/${encodeURIComponent(periodId)}/checklist`),
  })
}

export function periodsQuery() {
  return queryOptions({
    queryKey: closeKeys.periods,
    queryFn: () => apiGet<Page<FiscalPeriod>>('/api/periods', { query: { size: 200 } }),
  })
}

/** The period the close page opens on: the earliest REGULAR period that is not CLOSED (else the latest one). */
export function defaultPeriod(periods: readonly FiscalPeriod[]): FiscalPeriod | undefined {
  const regular = periods.filter((p) => p.kind === 'REGULAR').toSorted((a, b) => (a.startDate ?? '').localeCompare(b.startDate ?? ''))
  return regular.find((p) => p.status !== 'CLOSED') ?? regular.at(-1)
}

export function recurringQuery() {
  return queryOptions({
    queryKey: closeKeys.recurring,
    queryFn: () => apiGet<Page<RecurringJournal>>('/api/recurring-journals', { query: { size: 200 } }),
  })
}

export function latePostingsQuery(periodId: string) {
  return queryOptions({
    queryKey: closeKeys.late(periodId),
    queryFn: () => apiGet<{ items?: JournalSummary[] }>('/api/journals', { query: { late: true, originalPeriodId: periodId, limit: 200 } }),
  })
}

export const closeApi = {
  runProcedure: (periodId: string, procedure: ProcedureName) =>
    apiPost<ProcedureResult>(`/api/periods/${encodeURIComponent(periodId)}/procedures/${procedure}`, {}),
  moveTask: (task: CloseTask, to: string, reason?: string) =>
    apiPost<CloseTask | { approvalRequestId: string }>(`/api/close-tasks/${encodeURIComponent(task.id ?? '')}/transitions`, { to, reason }, { ifMatch: task.version }),
  movePeriod: (period: ChecklistPeriod, to: PeriodStatus, reason: string) =>
    apiPost<PeriodTransitionResult>(`/api/periods/${encodeURIComponent(period.id)}/transitions`, { to, reason }, { ifMatch: period.version }),
  createRecurring: (request: RecurringJournalRequest) =>
    apiPost<RecurringJournal>('/api/recurring-journals', request, { idempotencyKey: newIdempotencyKey() }),
  moveRecurring: (journal: RecurringJournal, to: 'ACTIVE' | 'RETIRED') =>
    apiPost<RecurringJournal>(`/api/recurring-journals/${encodeURIComponent(journal.id ?? '')}/transitions`, { to }, { ifMatch: journal.version }),
}

/** The web route of an evidence row (r2b 3.3: the link is built from `kind` and `id`). */
export function evidenceHref(evidence: Evidence): string | undefined {
  switch (evidence.kind) {
    case 'BANK_LINE':
      return `/app/workbench?line=${encodeURIComponent(evidence.id)}`
    case 'STATEMENT':
      return `/app/imports?statement=${encodeURIComponent(evidence.id)}`
    case 'JOURNAL':
      return `/app/journals/${encodeURIComponent(evidence.id)}`
    case 'APPROVAL':
      return `/app/approvals?request=${encodeURIComponent(evidence.id)}`
    case 'FINDING':
      return '/app/e-invoices/coverage'
    case 'FEE_INVOICE':
      return '/app/e-invoices/tie-out'
    case 'BUSINESS_EVENT':
      return `/app/journals?businessEventId=${encodeURIComponent(evidence.id)}`
    default:
      return undefined
  }
}
