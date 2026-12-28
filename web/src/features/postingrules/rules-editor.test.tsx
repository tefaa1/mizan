// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { mockApi, pageOf, renderPage } from '@/features/approvals/testing'
import { diffRows, failedCount } from '@/features/postingrules/api'
import { RulesetEditPage } from '@/features/postingrules/RulesetEditPage'

// The seed personas of the web tests carry no rules:author yet (R1 roles): grant it here.
vi.mock('@/features/auth/session', async (importOriginal) => {
  const original = await importOriginal<typeof import('@/features/auth/session')>()
  return { ...original, useSession: () => ({ ...original.useSession(), can: () => true }) }
})

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const ID = 'r-draft'
const draft = { id: ID, code: 'EG01-CUSTOM', versionNo: 1, kind: 'CUSTOM', purpose: 'STANDARD', state: 'DRAFT', version: 3, definition: { format: 1, code: 'EG01-CUSTOM', rules: [] } }
const simulation = {
  events: 2,
  changedEvents: 1,
  failedEvents: [],
  accounts: [{ accountId: 'a1', accountCode: '6220', nameEn: 'Fees', liveDebitMinor: 100, liveCreditMinor: 0, simulatedDebitMinor: 300, simulatedCreditMinor: 0, differenceMinor: 200 }],
}

describe('posting-rules editor (r2b P2, P3)', () => {
  it('saves with If-Match, simulates over a period, shows the TB diff and proposes', async () => {
    const calls = mockApi({
      [`GET /api/posting-rulesets/${ID}`]: () => draft,
      'GET /api/periods': () => pageOf([{ id: 'p-11', code: '2026-11', kind: 'REGULAR', status: 'OPEN' }]),
      [`PUT /api/posting-rulesets/${ID}`]: () => ({ ...draft, version: 4 }),
      [`POST /api/posting-rulesets/${ID}/transitions`]: (call) =>
        (call.body as { to: string }).to === 'SIMULATED' ? { ...draft, state: 'SIMULATED', version: 5, simulationResult: simulation } : { ...draft, state: 'PROPOSED', version: 6 },
    })
    renderPage(<RulesetEditPage />, { path: `/app/posting-rules/${ID}/edit`, pattern: '/app/posting-rules/:id/edit' })
    fireEvent.click(await screen.findByTestId('rules-save'))
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true))
    expect(calls.find((c) => c.method === 'PUT')?.headers['If-Match']).toBe('"3"')
    await waitFor(() => expect(screen.getByTestId('rules-period').querySelectorAll('option').length).toBe(2))
    fireEvent.change(screen.getByTestId('rules-period'), { target: { value: 'p-11' } })
    fireEvent.click(screen.getByTestId('rules-simulate'))
    expect(await screen.findByTestId('rules-diff-6220')).toBeTruthy()
    expect(screen.getByTestId('rules-state').getAttribute('data-state')).toBe('SIMULATED')
    fireEvent.change(screen.getByTestId('rules-effective-from'), { target: { value: '2027-01-01' } })
    fireEvent.change(screen.getByTestId('rules-reason'), { target: { value: 'Split courier fees' } })
    fireEvent.click(screen.getByTestId('rules-propose'))
    await waitFor(() => expect(screen.getByTestId('rules-state').getAttribute('data-state')).toBe('PROPOSED'))
    const propose = calls.filter((c) => c.method === 'POST').at(-1)
    expect(propose?.body).toEqual({ to: 'PROPOSED', effectiveFrom: '2027-01-01', reason: 'Split courier fees' })
    expect(propose?.headers['If-Match']).toBe('"5"')
  })

  it('reads the simulation result leniently', () => {
    expect(diffRows(simulation)).toHaveLength(1)
    expect(diffRows(null)).toEqual([])
    expect(failedCount({ failedEvents: [{}] })).toBe(1)
  })
})
