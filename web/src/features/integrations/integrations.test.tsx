// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import type { InboxEntry, OutboxEmail } from '@/features/integrations/api'
import { IntegrationsPage } from '@/features/integrations/IntegrationsPage'
import { connectorsOf, parseEml } from '@/features/integrations/model'
import { mockApi, pageOf, renderPage, stubMatchMedia } from '@/features/intake/testing'
import { stubLayout } from '@/test/dom'

let restoreLayout: () => void
let restoreMedia: () => void
beforeAll(() => {
  restoreLayout = stubLayout({ height: 600 })
  restoreMedia = stubMatchMedia()
})
afterAll(() => {
  restoreLayout()
  restoreMedia()
})
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const SHOP = '0e000000-0000-4000-8000-000000000001'
const FAILED_ID = '0f000000-0000-4000-8000-000000000001'
const DUP_ID = '0f000000-0000-4000-8000-000000000002'

const FAILED: InboxEntry = {
  id: FAILED_ID,
  connectorId: SHOP,
  connectorCode: 'SHOP',
  connectorName: 'Sabil store',
  connectorKind: 'SHOPIFY_MOCK',
  topic: 'orders/create',
  providerEventId: 'evt-1001',
  status: 'FAILED',
  attempts: 3,
  lastError: 'unknown SKU SB-XX',
  signatureOk: true,
  receivedAt: '2026-11-26T09:00:00Z',
  payload: { id: 1001 },
}
const DUPLICATE: InboxEntry = { ...FAILED, id: DUP_ID, providerEventId: 'evt-1001#dup-2', status: 'DUPLICATE', attempts: 0, lastError: undefined, receivedAt: '2026-11-26T09:01:00Z' }

const EMAIL: OutboxEmail = {
  documentId: '10000000-0000-4000-8000-000000000001',
  subject: 'Claim CLM-2026-0001 to Nile Express',
  to: ['claims@nile.example'],
  status: 'SENT',
  queuedAt: '2026-11-30T10:00:00Z',
  sentAt: '2026-11-30T10:00:05Z',
  attachments: [{ fileName: 'evidence.pdf', documentId: '10000000-0000-4000-8000-000000000002' }],
}

describe('integrations (screen 26)', () => {
  it('derives mock connectors from the inbox and replays a failed delivery', async () => {
    const calls = mockApi({
      'GET /api/webhook-inbox': () => pageOf([DUPLICATE, FAILED]),
      [`POST /api/webhook-inbox/${FAILED_ID}/replay`]: () => ({ ...FAILED, status: 'RECEIVED' }),
    })
    renderPage(<IntegrationsPage />, { persona: 'admin', path: '/app/integrations' })
    const card = await screen.findByTestId(`integrations-connector-${SHOP}`)
    expect(within(card).getByTestId(`integrations-connector-mock-${SHOP}`).textContent).toBe('Mock provider')
    expect(card.textContent).toContain('2 deliveries')

    const status = await screen.findByTestId(`integrations-status-${FAILED_ID}`)
    expect(status.getAttribute('data-state')).toBe('FAILED')
    expect((screen.getByTestId(`integrations-replay-${DUP_ID}`) as HTMLButtonElement).disabled).toBe(true)
    fireEvent.click(screen.getByTestId(`integrations-replay-${FAILED_ID}`))
    await waitFor(() => expect(calls.some((call) => call.method === 'POST' && call.path === `/api/webhook-inbox/${FAILED_ID}/replay`)).toBe(true))
    const replay = calls.find((call) => call.method === 'POST')!
    expect(replay.headers['idempotency-key']).toBeTruthy()

    fireEvent.change(screen.getByTestId('integrations-filter-status'), { target: { value: 'FAILED' } })
    await waitFor(() => expect(calls.some((call) => call.path === '/api/webhook-inbox' && call.query.get('status') === 'FAILED')).toBe(true))
    expect(document.querySelector('[data-ai-control]')).toBeNull()
  })

  it('opens an outbox e-mail in the viewer', async () => {
    mockApi({
      'GET /api/webhook-inbox': () => pageOf([]),
      'GET /api/outbox': () => pageOf([EMAIL]),
      [`GET /api/documents/${EMAIL.documentId}/content`]: () =>
        new Response('Subject: Claim CLM-2026-0001\r\nTo: claims@nile.example\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nDear Nile Express,\r\nplease find our claim attached.', { headers: { 'Content-Type': 'message/rfc822' } }),
    })
    renderPage(<IntegrationsPage />, { persona: 'admin', path: '/app/integrations?tab=outbox' })
    const row = await screen.findByTestId(`integrations-email-${EMAIL.documentId}`)
    fireEvent.keyDown(row, { key: 'Enter' })
    const body = await screen.findByTestId('integrations-email-body')
    expect(body.textContent).toContain('please find our claim attached.')
    expect(screen.getByTestId('integrations-email-attachments').textContent).toContain('evidence.pdf')
  })
})

describe('integrations model', () => {
  it('counts deliveries per connector and parses multipart e-mails', () => {
    const cards = connectorsOf([DUPLICATE, FAILED])
    expect(cards).toHaveLength(1)
    expect(cards[0]!.failed).toBe(1)
    const parsed = parseEml('Subject: x\nContent-Type: multipart/alternative; boundary="b1"\n\n--b1\nContent-Type: text/html\n\n<p>Hi</p>\n--b1\nContent-Type: text/plain\n\nHello there\n--b1--')
    expect(parsed.body).toBe('Hello there')
    expect(parsed.headers[0]).toEqual(['Subject', 'x'])
  })
})
