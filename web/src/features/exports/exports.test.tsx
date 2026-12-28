// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { isExportSettled, tieOutState } from '@/features/exports/api'
import { ExportsPage } from '@/features/exports/ExportsPage'
import { exclusionsOf, FINANCE_OPS_EXCLUSIONS } from '@/features/exports/model'
import { DOCUMENT_ID, EXPORT_ID, EXPORT_READY } from '@/features/reports/fixtures'
import { mockApi, renderPage, stubMatchMedia } from '@/features/reports/testing'
import { stubLayout } from '@/test/dom'

const PERIODS = [
  { id: 'p0', code: 'OPENING', kind: 'OPENING', status: 'CLOSED', startDate: '2026-10-01', endDate: '2026-10-31' },
  { id: 'p1', code: '2026-11', kind: 'REGULAR', status: 'OPEN', startDate: '2026-11-01', endDate: '2026-11-30' },
  { id: 'p2', code: '2026-12', kind: 'REGULAR', status: 'OPEN', startDate: '2026-12-01', endDate: '2026-12-31' },
]
const ENTITY = { entity: { code: 'EG01', nameEn: 'Sahra Botanicals Egypt (fictional)', mode: 'FINANCE_OPS', functionalCurrency: 'EGP' }, businessDate: '2026-12-02' }

let restoreLayout: () => void
let restoreMedia: () => void
beforeAll(() => {
  restoreLayout = stubLayout({ height: 480 })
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

describe('export model', () => {
  it('derives the tie-out state and when to stop polling', () => {
    expect(tieOutState(EXPORT_READY)).toBe('MATCHES')
    expect(tieOutState({ tieOut: { matches: false, rows: [] } })).toBe('DIFFERS')
    expect(tieOutState({ tieOut: null })).toBe('PENDING')
    expect(isExportSettled({ state: 'RUNNING', documentId: null, tieOut: null })).toBe(false)
    expect(isExportSettled({ state: 'FAILED', documentId: null, tieOut: null })).toBe(true)
    expect(isExportSettled(EXPORT_READY)).toBe(true)
  })

  it('names the Finance-ops exclusions when the API lists none', () => {
    expect(exclusionsOf(EXPORT_READY, 'FINANCE_OPS')).toBe(FINANCE_OPS_EXCLUSIONS)
    expect(exclusionsOf({ ...EXPORT_READY, mode: 'BOOKS' }, 'BOOKS')).toEqual([])
    const listed = [{ kind: 'BankLineMatched', journalCount: 12 }]
    expect(exclusionsOf({ ...EXPORT_READY, tieOut: { matches: true, rows: [], excluded: listed } }, 'FINANCE_OPS')).toBe(listed)
  })
})

describe('exports screen', () => {
  it('runs the generic CSV for the chosen period and shows the tie-out with "ties out" and the exclusions', async () => {
    let created = false
    const calls = mockApi({
      'GET /api/periods': () => PERIODS,
      'GET /api/entities/current': () => ENTITY,
      'GET /api/exports': () => ({ items: created ? [EXPORT_READY] : [], nextCursor: null }),
      'POST /api/exports': () => {
        created = true
        return { status: 202, body: { ...EXPORT_READY, state: 'RUNNING', documentId: null, tieOut: null } }
      },
      [`GET /api/exports/${EXPORT_ID}`]: () => EXPORT_READY,
    })
    renderPage(<ExportsPage />, { persona: 'accountant', path: '/app/exports' })

    const period = (await screen.findByTestId('exports-period')) as HTMLSelectElement
    await waitFor(() => expect(within(period).queryByText('November 2026')).not.toBeNull())
    expect(within(period).queryByText('Opening')).toBeNull()
    fireEvent.change(screen.getByTestId('exports-target'), { target: { value: 'GENERIC_CSV' } })
    fireEvent.change(period, { target: { value: '2026-11' } })
    fireEvent.click(screen.getByTestId('exports-run'))

    await waitFor(() => expect(calls.some((call) => call.method === 'POST')).toBe(true))
    const post = calls.find((call) => call.method === 'POST')
    expect(post?.body).toEqual({ target: 'GENERIC_CSV', period: '2026-11', scope: 'SUBLEDGER' })
    expect(post?.headers['Idempotency-Key']).toBeTruthy()

    const chip = await screen.findByTestId(`exports-tieout-${EXPORT_ID}`)
    await waitFor(() => expect(chip.getAttribute('data-state')).toBe('MATCHES'))
    expect(chip.textContent).toContain('Ties out')
    const row = screen.getByTestId('exports-tieout-row-1150')
    expect(row.querySelectorAll('[data-minor="41873520"]').length).toBe(2)
    expect(screen.getByTestId('exports-detail-checksum').textContent).toContain(EXPORT_READY.checksumSha256)
    expect(screen.getByTestId('exports-detail-download').getAttribute('href')).toBe(`/api/documents/${DOCUMENT_ID}/content`)
    const excluded = screen.getByTestId('exports-excluded')
    expect(within(excluded).getByTestId('exports-excluded-banklinematched')).toBeTruthy()
    expect(within(excluded).getByTestId('exports-excluded-opening-balance-clearing')).toBeTruthy()

    const listed = await screen.findByTestId(`exports-row-${EXPORT_ID}`)
    expect(within(listed).getByText('9f2c4e0d7b1a')).toBeTruthy()
    expect(within(listed).getByTestId(`exports-download-${EXPORT_ID}`)).toBeTruthy()
  })

  it('reads the journal feed page by page with the cursor it returns', async () => {
    const calls = mockApi({
      'GET /api/periods': () => PERIODS,
      'GET /api/entities/current': () => ENTITY,
      'GET /api/exports': () => ({ items: [], nextCursor: null }),
      'GET /api/journal-feed': (call) =>
        call.query.get('cursor') === 'c-20'
          ? { items: [{ journalId: 'j-21', number: 'JV-2026-000021', documentDate: '2026-11-03', sourceType: 'RemittanceVerified', amountMinor: 9_538_780, currency: 'EGP' }], nextCursor: null }
          : { items: [{ journalId: 'j-1', number: 'JV-2026-000001', documentDate: '2026-11-01', sourceType: 'GoLivePosted', amountMinor: 68_813_877, currency: 'EGP' }], nextCursor: 'c-20' },
    })
    renderPage(<ExportsPage />, { persona: 'auditor', path: '/app/exports' })
    fireEvent.click(await screen.findByTestId('exports-feed-start'))
    await screen.findByTestId('exports-feed-row-j-1')
    const cursor = screen.getByTestId('exports-feed-next-cursor')
    expect(cursor.getAttribute('data-cursor')).toBe('c-20')
    expect(screen.getByTestId('exports-feed-request').textContent).toContain('cursor=c-20')
    expect(calls.filter((call) => call.path === '/api/journal-feed')).toHaveLength(1)
  })
})
