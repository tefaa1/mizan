// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextRunStep } from './api'
import { BillsPage } from './BillsPage'
import { PaymentRunPage } from './PaymentRunPage'
import { mockApi, renderPage, stubMatchMedia } from './testing'

const RUN_ID = '01a27f3e-0000-7000-8000-000000000001'

const run = (state: string, version: number) => ({
  id: RUN_ID,
  number: 'RUN-EG01-2026-000001',
  state,
  currency: 'EGP',
  totalMinor: 18_249_500,
  paymentCount: 2,
  version,
  currentFileSha256: state === 'FILE_GENERATED' ? 'ab'.repeat(32) : undefined,
  payments: [
    { id: 'p1', number: 'PAY-EG01-2026-000001', partyName: 'Delta Packaging', method: 'TRANSFER', whtMinor: 26_500, amountMinor: 2_994_500, currency: 'EGP' },
    { id: 'p2', number: 'PAY-EG01-2026-000002', partyName: 'Alex Glass', method: 'CHEQUE', chequeNumber: '100241', whtMinor: 135_000, amountMinor: 15_255_000, currency: 'EGP' },
  ],
})

let restore: () => void
beforeEach(() => {
  restore = stubMatchMedia()
})
afterEach(() => {
  cleanup()
  restore()
  vi.unstubAllGlobals()
})

describe('payables', () => {
  it('lists bills and filters by state', async () => {
    const calls = mockApi({
      'GET /api/bills': () => ({
        items: [{ id: 'b1', number: 'BILL-EG01-2026-000001', partyName: 'Delta Packaging', state: 'APPROVED', totalMinor: 3_237_600, openMinor: 3_237_600, currency: 'EGP', dueDate: '2026-12-10' }],
        page: 0,
        size: 200,
        total: 1,
      }),
    })
    renderPage(<BillsPage />, { path: '/app/bills', permissions: ['payables:read'] })
    const row = (await screen.findByTestId('bills-row-BILL-EG01-2026-000001')).closest('tr')!
    expect(row.textContent).toContain('Delta Packaging')
    expect(row.textContent).toContain('32,376.00')
    fireEvent.click(screen.getByTestId('bills-state-APPROVED'))
    await waitFor(() => expect(calls.some((c) => c.query.get('state') === 'APPROVED')).toBe(true))
  })

  it('releases a run with the hash of the file the treasurer saw', async () => {
    const calls = mockApi({
      [`GET /api/payment-runs/${RUN_ID}`]: () => run('FILE_GENERATED', 3),
      [`POST /api/payment-runs/${RUN_ID}/transitions`]: () => run('RELEASED', 4),
    })
    renderPage(<PaymentRunPage />, { path: `/app/payment-runs/${RUN_ID}`, pattern: '/app/payment-runs/:id', persona: 'treasurer', permissions: ['payables:read', 'payments:release'] })
    expect((await screen.findByTestId('run-total')).textContent).toContain('182,495.00')
    expect(screen.getByTestId('run-payment-PAY-EG01-2026-000002').closest('tr')?.textContent).toContain('CHEQUE 100241')
    fireEvent.click(screen.getByTestId('run-release'))
    await waitFor(() => expect(screen.getByTestId('run-state').getAttribute('data-state')).toBe('RELEASED'))
    const post = calls.find((c) => c.method === 'POST')!
    expect(post.body).toMatchObject({ to: 'RELEASED', fileSha256: 'ab'.repeat(32) })
    expect(post.headers['If-Match'] ?? post.headers['if-match']).toBe('"3"')
  })

  it('offers no action to a reader and maps run states to steps', async () => {
    mockApi({ [`GET /api/payment-runs/${RUN_ID}`]: () => run('DRAFT', 0) })
    renderPage(<PaymentRunPage />, { path: `/app/payment-runs/${RUN_ID}`, pattern: '/app/payment-runs/:id', persona: 'auditor', permissions: ['payables:read'] })
    await screen.findByTestId('run-total')
    expect(screen.queryByTestId('run-submit')).toBeNull()
    expect([nextRunStep('DRAFT'), nextRunStep('APPROVED'), nextRunStep('RELEASED')]).toEqual(['SUBMITTED', 'FILE_GENERATED', null])
  })
})
