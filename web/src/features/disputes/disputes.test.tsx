// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { mockApi, pageOf, renderPage, stubMatchMedia } from '@/features/banking/testing'
import { SWIFT_TERMS } from '@/features/providers/fixtures'
import { stubLayout } from '@/test/dom'
import { ClaimPage } from './ClaimPage'
import { EvidencePackPage } from './EvidencePackPage'
import { ExceptionsPage } from './ExceptionsPage'
import { CLAIM_ID, draftClaim, EX_058, EX_948, EX_970, EX_NILE_FEE, EXCEPTIONS, respondedClaim, SWIFT_ID } from './fixtures'
import { outstandingLines, outstandingTotal, planAllocation } from './recovery'

const CLOCK = { asOfDate: '2026-12-02', entityTimeZone: 'Africa/Cairo', nextBusinessDay: '2026-12-03' }
const CONTRACT = { providerPartyId: SWIFT_ID, providerCode: 'SWIFT', kind: 'COURIER', version: 1, effectiveFrom: '2024-01-01', terms: SWIFT_TERMS }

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

describe('recovery allocation preview', () => {
  it('allocates automatically when the amount equals the accepted total', () => {
    const lines = outstandingLines(respondedClaim())
    expect(lines.map((item) => item.exceptionId)).toEqual([EX_948, EX_970])
    expect(outstandingTotal(lines)).toBe(168_300)
    expect(planAllocation(lines, 168_300, 'CREDIT_NOTE', {})).toEqual({
      mode: 'auto',
      allocations: [
        { exceptionId: EX_948, amountMinor: 90_600 },
        { exceptionId: EX_970, amountMinor: 77_700 },
      ],
    })
  })

  it('needs a manual split for any other amount and flags shares above a line', () => {
    const lines = outstandingLines(respondedClaim())
    const plan = planAllocation(lines, 100_000, 'CREDIT_NOTE', { [EX_948]: 95_000, [EX_970]: 5_000 })
    expect(plan).toMatchObject({ mode: 'manual', allocatedMinor: 100_000, remainingMinor: 0, overLines: [EX_948], valid: false })
    expect(planAllocation(lines, null, 'CREDIT_NOTE', {})).toEqual({ mode: 'empty' })
    expect(planAllocation(lines, 5, 'LUMP_SUM', {})).toEqual({ mode: 'lumpSum' })
  })
})

describe('exceptions screen', () => {
  it('creates a claim from the selected delivered-not-remitted exceptions and opens it', async () => {
    const calls = mockApi({
      'GET /api/exceptions': (call) => {
        const types = call.query.getAll('type')
        return { items: types.length > 0 ? EXCEPTIONS.filter((item) => types.includes(item.type ?? '')) : EXCEPTIONS, nextCursor: null }
      },
      'GET /api/demo/clock': () => CLOCK,
      'POST /api/claims': () => ({ status: 201, body: draftClaim() }),
    })
    const { router } = renderPage(<ExceptionsPage />, { persona: 'analyst', path: '/app/exceptions' })

    const capped = await screen.findByTestId(`exceptions-state-${EX_058}`)
    expect(capped.getAttribute('data-state')).toBe('OPEN')
    for (const id of [EX_948, EX_970, EX_058]) fireEvent.click(await screen.findByTestId(`exceptions-select-${id}`))
    fireEvent.click(screen.getByTestId('exceptions-create-claim'))

    await waitFor(() => expect(calls.some((call) => call.method === 'POST' && call.path === '/api/claims')).toBe(true))
    expect(calls.find((call) => call.path === '/api/claims')?.body).toMatchObject({ exceptionIds: [EX_948, EX_970, EX_058] })
    await waitFor(() => expect(router.state.location.pathname).toBe(`/app/claims/${CLAIM_ID}`))
  })

  it('shows the expiring queue and the fee overcharge’s deadline', async () => {
    mockApi({
      'GET /api/exceptions': () => ({ items: EXCEPTIONS, nextCursor: null }),
      'GET /api/demo/clock': () => CLOCK,
    })
    renderPage(<ExceptionsPage />, { persona: 'analyst', path: '/app/exceptions' })
    expect(await screen.findByTestId(`exceptions-state-${EX_NILE_FEE}`)).toBeTruthy()
    expect(await screen.findByTestId('exceptions-expiring-banner')).toBeTruthy()
    expect(document.querySelector('[data-ai-control]')).toBeNull()
  })
})

describe('claim screen', () => {
  it('shows the capped claimable amounts and submits the draft with If-Match', async () => {
    let submitted = false
    const calls = mockApi({
      [`GET /api/claims/${CLAIM_ID}`]: () => ({ body: submitted ? draftClaim({ state: 'SUBMITTED', submittedOn: '2026-12-02', version: 2 }) : draftClaim(), etag: submitted ? '"2"' : '"1"' }),
      [`GET /api/providers/${SWIFT_ID}/contract`]: () => CONTRACT,
      'GET /api/demo/clock': () => CLOCK,
      [`POST /api/claims/${CLAIM_ID}/submit`]: () => {
        submitted = true
        return draftClaim({ state: 'SUBMITTED', submittedOn: '2026-12-02', version: 2 })
      },
    })
    renderPage(<ClaimPage />, { persona: 'analyst', path: `/app/claims/${CLAIM_ID}`, pattern: '/app/claims/:id' })

    expect((await screen.findByTestId(`claim-line-claimable-${EX_058}`)).getAttribute('data-minor')).toBe('200000')
    expect(screen.getByTestId(`claim-line-claimable-${EX_948}`).getAttribute('data-minor')).toBe('90600')
    expect(screen.getByTestId('claim-state').getAttribute('data-state')).toBe('DRAFT')
    expect(screen.getByTestId('claim-download-csv').getAttribute('href')).toBe(`/api/claims/${CLAIM_ID}/evidence.csv`)

    fireEvent.click(screen.getByTestId('claim-submit'))
    await waitFor(() => expect(submitted).toBe(true))
    const post = calls.find((call) => call.path.endsWith('/submit'))
    expect(post?.headers['If-Match']).toBe('"1"')
    expect(post?.body).toEqual({ digits: 'LATIN' })
    await waitFor(() => expect(screen.getByTestId('claim-state').getAttribute('data-state')).toBe('SUBMITTED'))
  })

  it('records the courier’s credit note for the accepted total with an Idempotency-Key', async () => {
    let recorded: unknown
    const calls = mockApi({
      [`GET /api/claims/${CLAIM_ID}`]: () => respondedClaim(),
      [`GET /api/providers/${SWIFT_ID}/contract`]: () => CONTRACT,
      'GET /api/demo/clock': () => CLOCK,
      [`POST /api/claims/${CLAIM_ID}/recoveries`]: (call) => {
        recorded = call.body
        return { status: 201, body: respondedClaim({ state: 'SETTLED', recoveredMinor: 168_300, version: 6 }) }
      },
    })
    renderPage(<ClaimPage />, { persona: 'analyst', path: `/app/claims/${CLAIM_ID}`, pattern: '/app/claims/:id' })

    expect((await screen.findByTestId(`claim-line-decision-${EX_058}`)).getAttribute('data-state')).toBe('REJECTED')
    expect(screen.queryByTestId(`claim-accept-rejection-${EX_058}`)).toBeNull()
    fireEvent.click(screen.getByTestId('claim-record-recovery'))
    const drawer = await screen.findByTestId('claim-recovery-drawer')
    const kind = within(drawer).getByTestId('claim-recovery-kind') as HTMLSelectElement
    fireEvent.change(kind, { target: { value: 'CREDIT_NOTE' } })
    fireEvent.change(within(drawer).getByTestId('claim-recovery-number'), { target: { value: 'SWF-CN-2026-0042' } })
    fireEvent.change(within(drawer).getByTestId('claim-recovery-net'), { target: { value: '1683.00' } })
    expect(within(drawer).getByTestId(`claim-recovery-share-${EX_948}`).getAttribute('data-minor')).toBe('90600')
    fireEvent.click(within(drawer).getByTestId('claim-recovery-submit'))

    await waitFor(() => expect(recorded).toBeDefined())
    expect(recorded).toMatchObject({ kind: 'CREDIT_NOTE', documentNumber: 'SWF-CN-2026-0042', amountMinor: 168_300, netMinor: 168_300, vatMinor: 0, currency: 'EGP' })
    const post = calls.find((call) => call.path.endsWith('/recoveries'))
    expect(post?.headers['If-Match']).toBe('"5"')
    expect(post?.headers['Idempotency-Key']).toBeTruthy()
  })

  it('lets the finance manager accept the rejection', async () => {
    let closed = false
    const calls = mockApi({
      [`GET /api/claims/${CLAIM_ID}`]: () =>
        closed ? respondedClaim({ state: 'CLOSED', recoveredMinor: 168_300, version: 7 }) : respondedClaim({ state: 'SETTLED', recoveredMinor: 168_300, version: 6 }),
      [`GET /api/providers/${SWIFT_ID}/contract`]: () => CONTRACT,
      'GET /api/demo/clock': () => CLOCK,
      [`POST /api/claims/${CLAIM_ID}/lines/${EX_058}/accept-rejection`]: () => {
        closed = true
        return respondedClaim({ state: 'CLOSED', recoveredMinor: 168_300, version: 7 })
      },
    })
    renderPage(<ClaimPage />, { persona: 'finance_manager', path: `/app/claims/${CLAIM_ID}`, pattern: '/app/claims/:id' })
    fireEvent.click(await screen.findByTestId(`claim-accept-rejection-${EX_058}`))
    await waitFor(() => expect(calls.some((call) => call.path.endsWith('/accept-rejection'))).toBe(true))
    expect(calls.find((call) => call.path.endsWith('/accept-rejection'))?.headers['If-Match']).toBe('"6"')
    await waitFor(() => expect(screen.getByTestId('claim-state').getAttribute('data-state')).toBe('CLOSED'))
  })
})

describe('evidence pack', () => {
  it('prints bilingually with English and Arabic passages', async () => {
    mockApi({
      [`GET /api/claims/${CLAIM_ID}`]: () => draftClaim(),
      [`GET /api/providers/${SWIFT_ID}/contract`]: () => CONTRACT,
      'GET /api/entities/current': () => ({ code: 'EG01', nameEn: 'Sahra Botanicals Egypt (fictional)', nameAr: 'صحرا بوتانيكالز مصر (شركة وهمية)' }),
      [`GET /api/claims/${CLAIM_ID}/evidence.csv`]: () => 'line,awb\n1,SW40319948\n',
      'GET /api/providers': () => pageOf([]),
    })
    renderPage(<EvidencePackPage />, { persona: 'analyst', path: `/app/claims/${CLAIM_ID}/evidence`, pattern: '/app/claims/:id/evidence' })

    const pack = await screen.findByTestId('evidence-pack')
    const root = pack.closest('[data-print-lang]') ?? document.querySelector('[data-print-lang]')
    expect(root?.getAttribute('data-print-lang')).toBe('bilingual')
    await screen.findByTestId(`evidence-line-${EX_058}`)
    expect(document.querySelector('[data-print-lang] [lang="ar"]')).toBeTruthy()
    expect(screen.getByTestId('evidence-total-claimable').getAttribute('data-minor')).toBe('367700')
  })
})
