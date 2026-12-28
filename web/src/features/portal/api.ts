import type { components } from '@/api/schema'
import { apiPost, newIdempotencyKey } from '@/lib/api'
import { apiQuery } from '@/lib/query'

/** Portal API (r2a 6.4 Q1-Q5); the party is always the session's. Types are the generated OpenAPI schemas. */
type Schemas = components['schemas']

export type PortalMe = Schemas['PortalMe']
export type PortalSpend = Schemas['PortalSpend']
export type PortalRequestResult = Schemas['PortalRequestResult']
export type PortalRequestCommand = Schemas['PortalRequestCommand']

/** An advance or claim row of Q2 (the API sends them as JSON objects). */
export type SpendRow = {
  id: string
  number: string
  state: string
  kind?: string
  amountMinor?: number
  totalMinor?: number
  openMinor?: number
  currency: string
  purpose?: string
  partyName?: string
}

export const portalKeys = {
  me: ['portal', 'me'] as const,
  spend: ['portal', 'spend'] as const,
}

export const meQuery = apiQuery<PortalMe>(portalKeys.me, '/api/portal/me')
export const spendQuery = apiQuery<PortalSpend>(portalKeys.spend, '/api/portal/spend')

/** Q5: multipart `command` (+ files); one Idempotency-Key per user intent, created by the caller. */
export function submitRequest(command: PortalRequestCommand, idempotencyKey: string, files: Record<string, File> = {}): Promise<PortalRequestResult> {
  const form = new FormData()
  form.append('command', new Blob([JSON.stringify(command)], { type: 'application/json' }))
  for (const [name, file] of Object.entries(files)) form.append(name, file)
  return apiPost<PortalRequestResult>('/api/portal/requests', form, { idempotencyKey })
}

export { newIdempotencyKey }

/** Amount typed in major units ("1,500.50") to minor units; null when not a positive amount. */
export function toMinor(text: string): number | null {
  const clean = text.replace(/,/g, '').trim()
  if (!/^\d+(\.\d{1,2})?$/.test(clean)) return null
  const minor = Math.round(Number(clean) * 100)
  return minor > 0 ? minor : null
}
