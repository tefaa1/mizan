import type { components } from '@/api/schema'
import { apiGet, type QueryParams } from '@/lib/api'
import { pagedQuery } from '@/lib/query'

export type AuditChainStatus = components['schemas']['AuditChainStatus']

export type ActorKind = 'HUMAN' | 'RULE' | 'AI' | 'SYSTEM'

export const ACTOR_KINDS: readonly ActorKind[] = ['HUMAN', 'RULE', 'AI', 'SYSTEM']

/** GET /api/audit-events item (platform AuditEventDto, generated). */
export type AuditEvent = components['schemas']['AuditEventDto']

/** Filters accepted by the API (all exact matches). */
export const AUDIT_FILTER_KEYS = ['actorKind', 'action', 'entityType', 'entityId'] as const

export const auditKeys = {
  all: ['audit'] as const,
  list: (query: QueryParams) => ['audit', 'list', query] as const,
}

/** Newest first, 50 per page, loaded with "Load more" (SPEC endpoint `/api/audit-events`; `/api/audit` is its alias). */
export function auditListQuery(query: QueryParams) {
  return pagedQuery<AuditEvent>(auditKeys.list(query), '/api/audit-events', { query, size: 50 })
}

/** The hash-chain status of the tenant's audit trail (r2b 6.6), from the same endpoint as the list. */
export async function verifyAuditChain(): Promise<AuditChainStatus> {
  const page = await apiGet<{ chain?: AuditChainStatus }>('/api/audit-events', { query: { size: 1 } })
  return page.chain ?? {}
}

/** Link to the audit trail of one entity, for "History" buttons on business screens. */
export function auditTrailPath(entityType: string, entityId: string): string {
  return `/app/audit?${new URLSearchParams({ entityType, entityId }).toString()}`
}

/** Rows of a CSV export of the loaded events; cells are escaped against formula injection (SPEC: CSV safety). */
export function auditCsv(events: readonly AuditEvent[]): string {
  const header = ['at', 'actorKind', 'actorName', 'actorUserId', 'action', 'entityType', 'entityId', 'summary']
  const rows = events.map((event) => [event.at, event.actorKind, event.actorName, event.actorUserId, event.action, event.entityType, event.entityId, event.summary])
  return [header, ...rows].map((row) => row.map(csvCell).join(',')).join('\r\n')
}

export function csvCell(value: string | null | undefined): string {
  let text = value ?? ''
  // the server's rule (CsvSafe, PRODUCT 8.9): the first character, or the first after leading spaces, must not start a
  // formula; a leading LF counts like CR, since some importers trim it and evaluate the rest
  if (/^ *[=+\-@\t\r\n]/.test(text)) text = `'${text}`
  return /[",\r\n']/.test(text) ? `"${text.replace(/"/g, '""')}"` : text
}
