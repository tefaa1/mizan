import { api, type PageResponse, type QueryParams } from '@/lib/api'

export type JobStatus = 'READY' | 'RUNNING' | 'DONE' | 'DEAD'

export const JOB_STATUSES: readonly JobStatus[] = ['READY', 'RUNNING', 'DONE', 'DEAD']

/** GET /api/admin/jobs item (backend JobDto, Sanf port). `lockedAt` is when the last attempt started. */
export type Job = {
  id: string
  type: string
  status: JobStatus
  attempts: number
  maxAttempts: number
  runAt: string
  lockedAt: string | null
  lastError: string | null
  createdAt: string
  updatedAt: string
  payload: Record<string, unknown> | null
}

export type JobStats = Partial<Record<JobStatus, number>>

export const jobKeys = {
  all: ['admin', 'jobs'] as const,
  list: (query: QueryParams) => ['admin', 'jobs', 'list', query] as const,
  stats: ['admin', 'jobs', 'stats'] as const,
}

export const jobsApi = {
  /** Newest first; page is zero-based. */
  list: (query: QueryParams, signal?: AbortSignal) => api.get<PageResponse<Job>>('/api/admin/jobs', { query, signal }),
  stats: (signal?: AbortSignal) => api.get<JobStats>('/api/admin/jobs/stats', { signal }),
  /** Gives a DEAD job a fresh set of attempts. */
  retry: (id: string) => api.post<Job>(`/api/admin/jobs/${encodeURIComponent(id)}/retry`),
}
