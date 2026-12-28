// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mockApi, renderPage, stubMatchMedia } from '@/features/payables/testing'
import { toMinor } from './api'
import { PortalSpendPage } from './PortalSpendPage'

let restore: () => void
beforeEach(() => {
  restore = stubMatchMedia()
})
afterEach(() => {
  cleanup()
  restore()
  vi.unstubAllGlobals()
})

describe('portal spending', () => {
  it('shows the balance and advances and requests an advance once per intent', async () => {
    const calls = mockApi({
      'GET /api/portal/me': () => ({ partyName: 'Omar Said', currency: 'EGP', openBalanceMinor: 45_000, lineManager: false }),
      'GET /api/portal/spend': () => ({ advances: [{ id: 'a1', number: 'ADV-EG01-2026-000001', state: 'CLEARED', amountMinor: 300_000, currency: 'EGP', purpose: 'Trip to Alexandria' }], claims: [], team: [] }),
      'POST /api/portal/requests': () => ({ status: 201, body: { kind: 'ADVANCE', id: 'a2', number: 'ADV-EG01-2026-000002', state: 'REQUESTED' } }),
    })
    renderPage(<PortalSpendPage />, { path: '/portal/spend', permissions: ['portal:spend'] })
    expect((await screen.findByTestId('portal-open-balance')).textContent).toContain('450.00')
    expect(screen.getByTestId('portal-advances-ADV-EG01-2026-000001')).toBeTruthy()
    fireEvent.click(screen.getByTestId('portal-advance-new'))
    fireEvent.change(screen.getByTestId('portal-advance-amount'), { target: { value: '1,500' } })
    fireEvent.change(screen.getByTestId('portal-advance-purpose'), { target: { value: 'Supplier visit' } })
    fireEvent.click(screen.getByTestId('portal-advance-submit'))
    await waitFor(() => expect(screen.getByTestId('portal-advance-result').textContent).toContain('ADV-EG01-2026-000002'))
    const post = calls.find((c) => c.method === 'POST')!
    expect(post.headers['Idempotency-Key'] ?? post.headers['idempotency-key']).toBeTruthy()
  })

  it('parses amounts typed in major units', () => {
    expect(toMinor('1,500.50')).toBe(150_050)
    expect(toMinor('0')).toBeNull()
    expect(toMinor('12.345')).toBeNull()
  })
})
