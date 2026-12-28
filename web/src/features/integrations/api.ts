import type { components } from '@/api/schema'
import { apiPost, newIdempotencyKey, request, type QueryParams } from '@/lib/api'
import { pagedQuery } from '@/lib/query'

/** Integrations hub API (docs/spec/platform.md sections 12 and 15). Payload types come from the generated OpenAPI types. */
type Schemas = components['schemas']

export type InboxEntry = Schemas['InboxEntry']
export type OutboxEmail = Schemas['OutboxEmail']
export type ConnectorKind = NonNullable<InboxEntry['connectorKind']>

export const CONNECTOR_KINDS: readonly ConnectorKind[] = ['SHOPIFY_MOCK', 'COURIER_FEED_MOCK', 'FX_MOCK']
export const INBOX_STATUSES = ['RECEIVED', 'PROCESSED', 'FAILED', 'DUPLICATE'] as const
/** The API replays FAILED and PROCESSED deliveries (else 409 `webhook_not_replayable`). */
export const REPLAYABLE: ReadonlySet<string> = new Set(['FAILED', 'PROCESSED'])

export const integrationsKeys = {
  all: ['integrations'] as const,
  inbox: (query: QueryParams) => ['integrations', 'inbox', query] as const,
  connectors: ['integrations', 'connectors'] as const,
  outbox: ['integrations', 'outbox'] as const,
  email: (documentId: string) => ['integrations', 'email', documentId] as const,
}

/** GET /api/webhook-inbox: newest first, offset pages. */
export function inboxQuery(query: QueryParams) {
  return pagedQuery<InboxEntry>(integrationsKeys.inbox(query), '/api/webhook-inbox', { query, size: 50 })
}

/** GET /api/outbox: the simulated e-mails, newest first. */
export function outboxQuery() {
  return pagedQuery<OutboxEmail>(integrationsKeys.outbox, '/api/outbox', { size: 50 })
}

/**
 * The OpenAPI has no connector list (Connectors.list is not exposed), so the connector cards are derived from the
 * deliveries of the inbox: one recent page (200 rows) gives every connector that ever delivered.
 */
export function connectorSampleQuery() {
  return pagedQuery<InboxEntry>(integrationsKeys.connectors, '/api/webhook-inbox', { size: 200 })
}

/** POST /api/webhook-inbox/{id}/replay: marks the delivery RECEIVED again and queues its processing. */
export function replayDelivery(id: string) {
  return apiPost<InboxEntry | undefined>(`/api/webhook-inbox/${id}/replay`, undefined, { idempotencyKey: newIdempotencyKey() })
}

/**
 * POST /mock/shopify/connectors/{connectorId}/events (profile `mocks`, hidden from the OpenAPI): the mock store signs
 * and delivers one COD order through the real webhook endpoint. The response is not part of the contract.
 */
export function sendMockOrder(connectorId: string) {
  return apiPost<unknown>(`/mock/shopify/connectors/${connectorId}/events`, {})
}

/** The stored `.eml` of an outbox e-mail (GET /api/documents/{id}/content), as text. */
export function emailSourceQuery(documentId: string) {
  return {
    queryKey: integrationsKeys.email(documentId),
    queryFn: ({ signal }: { signal: AbortSignal }) => request<unknown>(`/api/documents/${documentId}/content`, { signal, headers: { Accept: 'message/rfc822, text/plain, */*' } }),
    staleTime: Infinity,
  }
}
