import type { ConnectorKind, InboxEntry } from '@/features/integrations/api'

export type ConnectorCard = {
  id: string
  code: string
  name: string
  kind: ConnectorKind | undefined
  deliveries: number
  failed: number
  lastReceivedAt: string | undefined
}

/** Connectors seen in the inbox, in first-seen order (the inbox is newest first), with their delivery counts. */
export function connectorsOf(entries: readonly InboxEntry[]): ConnectorCard[] {
  const byId = new Map<string, ConnectorCard>()
  for (const entry of entries) {
    if (!entry.connectorId) continue
    let card = byId.get(entry.connectorId)
    if (!card) {
      card = {
        id: entry.connectorId,
        code: entry.connectorCode ?? entry.connectorId.slice(0, 8),
        name: entry.connectorName ?? entry.connectorCode ?? entry.connectorId.slice(0, 8),
        kind: entry.connectorKind,
        deliveries: 0,
        failed: 0,
        lastReceivedAt: entry.receivedAt,
      }
      byId.set(entry.connectorId, card)
    }
    card.deliveries += 1
    if (entry.status === 'FAILED') card.failed += 1
    if (entry.receivedAt && (!card.lastReceivedAt || entry.receivedAt > card.lastReceivedAt)) card.lastReceivedAt = entry.receivedAt
  }
  return [...byId.values()]
}

export type ParsedEmail = { headers: [string, string][]; body: string; html: boolean }

/** Splits a stored `.eml` into its top headers and body (enough for the viewer; multipart bodies show their text part). */
export function parseEml(source: string): ParsedEmail {
  const text = source.replace(/\r\n/g, '\n')
  const split = text.indexOf('\n\n')
  const head = split < 0 ? text : text.slice(0, split)
  let body = split < 0 ? '' : text.slice(split + 2)
  const headers: [string, string][] = []
  for (const line of head.split('\n')) {
    if (/^[ \t]/.test(line) && headers.length > 0) headers[headers.length - 1]![1] += ` ${line.trim()}`
    else {
      const colon = line.indexOf(':')
      if (colon > 0) headers.push([line.slice(0, colon).trim(), line.slice(colon + 1).trim()])
    }
  }
  const contentType = headers.find(([name]) => name.toLowerCase() === 'content-type')?.[1] ?? 'text/plain'
  const boundary = /boundary="?([^";]+)"?/i.exec(contentType)?.[1]
  let html = /text\/html/i.test(contentType)
  if (boundary) {
    const parts = body.split(`--${boundary}`).map((part) => part.replace(/^\n/, ''))
    const pick = parts.find((part) => /content-type:\s*text\/plain/i.test(part)) ?? parts.find((part) => /content-type:\s*text\/html/i.test(part))
    if (pick) {
      html = !/content-type:\s*text\/plain/i.test(pick)
      const start = pick.indexOf('\n\n')
      body = start < 0 ? pick : pick.slice(start + 2)
    }
  }
  if (html) body = body.replace(/<br\s*\/?>/gi, '\n').replace(/<\/(p|div|tr|h\d)>/gi, '\n').replace(/<[^>]+>/g, '').replace(/&nbsp;/g, ' ').replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>')
  return { headers, body: body.trim(), html }
}

/** An attachment entry of `OutboxEmail.attachments` (free JSON): its file name and document id when present. */
export function attachmentOf(value: unknown): { name: string; documentId: string | undefined } {
  if (value && typeof value === 'object') {
    const record = value as Record<string, unknown>
    const name = [record.fileName, record.filename, record.name].find((candidate) => typeof candidate === 'string') as string | undefined
    const documentId = typeof record.documentId === 'string' ? record.documentId : undefined
    return { name: name ?? documentId ?? JSON.stringify(value), documentId }
  }
  return { name: String(value), documentId: undefined }
}
