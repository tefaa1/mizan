import { defineStatuses } from '@/components/kit'
import type { ExportJob, ExportRequest, JournalFeedEntry } from '@/features/reports/api-types'
import { apiPost, newIdempotencyKey } from '@/lib/api'
import { apiQuery, cursorQuery } from '@/lib/query'

/** Queries and commands of screen 22 (exports and the journal feed). Keys start with the feature. */

export const exportKeys = {
  all: ['exports'] as const,
  list: ['exports', 'list'] as const,
  detail: (id: string) => ['exports', 'detail', id] as const,
  feed: ['exports', 'journal-feed'] as const,
}

/** GET /api/exports, newest first (cursor pages). */
export const exportsListQuery = cursorQuery<ExportJob>(exportKeys.list, '/api/exports', { query: { limit: 50 } })

/** GET /api/exports/{id}, with the tie-out once it has run. */
export function exportQuery(id: string) {
  return apiQuery<ExportJob>(exportKeys.detail(id), `/api/exports/${encodeURIComponent(id)}`)
}

/** GET /api/journal-feed: posted journals in posting order; `nextCursor` resumes where the last call stopped. */
export const journalFeedQuery = cursorQuery<JournalFeedEntry>(exportKeys.feed, '/api/journal-feed', { query: { limit: 20 } })

/** POST /api/exports; idempotent per (target, entity, period, version) on the server, and per click here. */
export function runExport(request: ExportRunRequest): Promise<ExportRunResult> {
  return apiPost<ExportRunResult>('/api/exports', request, { idempotencyKey: newIdempotencyKey() })
}

/** Content of the export's CSV document (same-origin cookie session). */
export function documentContentHref(documentId: string): string {
  return `/api/documents/${encodeURIComponent(documentId)}/content`
}

/** Targets offered: R1's generic CSV and R2b's Zoho Books manual-journal CSV. */
export const EXPORT_TARGETS = ['GENERIC_CSV', 'ZOHO_BOOKS_JOURNAL_CSV'] as const

/** R2b scopes: SUBLEDGER (R1 behaviour) or FULL (every journal; Books mode only). */
export const EXPORT_SCOPES = ['SUBLEDGER', 'FULL'] as const
export type ExportScope = (typeof EXPORT_SCOPES)[number]

/**
 * The R2b request and answer members (target ZOHO_BOOKS_JOURNAL_CSV, scope, reused). They are in the backend DTOs;
 * until the integrator regenerates openapi.json they are declared here on top of the generated types.
 */
export type ExportRunRequest = Omit<ExportRequest, 'target'> & { target: (typeof EXPORT_TARGETS)[number]; scope?: ExportScope }
export type ExportRunResult = ExportJob & { scope?: ExportScope; reused?: boolean }

/** An export that may still change: poll it. */
export function isExportSettled(job: Pick<ExportJob, 'state' | 'documentId' | 'tieOut'>): boolean {
  if (job.state === 'FAILED') return true
  return Boolean(job.documentId) && Boolean(job.tieOut)
}

export const EXPORT_STATES = defineStatuses({
  QUEUED: { tone: 'progress', label: 'exports.state.QUEUED' },
  RUNNING: { tone: 'progress', label: 'exports.state.RUNNING' },
  READY: { tone: 'positive', label: 'exports.state.READY' },
  DONE: { tone: 'positive', label: 'exports.state.READY' },
  COMPLETED: { tone: 'positive', label: 'exports.state.READY' },
  FAILED: { tone: 'negative', label: 'exports.state.FAILED' },
})

/** The tie-out's result as a status: MATCHES or DIFFERS (PENDING while it runs). */
export const TIE_OUT_STATES = defineStatuses({
  MATCHES: { tone: 'positive', label: 'exports.tieOut.MATCHES' },
  DIFFERS: { tone: 'negative', label: 'exports.tieOut.DIFFERS' },
  PENDING: { tone: 'progress', label: 'exports.tieOut.PENDING' },
})

export function tieOutState(job: Pick<ExportJob, 'tieOut'>): 'MATCHES' | 'DIFFERS' | 'PENDING' {
  if (!job.tieOut) return 'PENDING'
  return job.tieOut.matches ? 'MATCHES' : 'DIFFERS'
}
