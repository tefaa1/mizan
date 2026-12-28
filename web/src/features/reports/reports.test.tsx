// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { isFormulaSafe } from '@/features/reports/csv'
import { AGING, RECON, SOA_SWIFT, SWIFT_ID, WATERFALL_NOVEMBER, WATERFALL_TO_DATE } from '@/features/reports/fixtures'
import { orderRows, matchRate } from '@/features/reports/recon'
import { ReportsPage } from '@/features/reports/ReportsPage'
import { statementCsv } from '@/features/reports/soa'
import { StatementOfAccountPrintPage } from '@/features/reports/StatementOfAccountPrintPage'
import { mockApi, renderPage, stubMatchMedia } from '@/features/reports/testing'
import { toWaterfallFigure } from '@/features/reports/waterfall'
import { stubLayout } from '@/test/dom'

const PERIODS = [
  { id: 'p0', code: 'OPENING', kind: 'OPENING', status: 'CLOSED', startDate: '2026-10-01', endDate: '2026-10-31' },
  { id: 'p1', code: '2026-11', kind: 'REGULAR', status: 'OPEN', startDate: '2026-11-01', endDate: '2026-11-30' },
  { id: 'p2', code: '2026-12', kind: 'REGULAR', status: 'OPEN', startDate: '2026-12-01', endDate: '2026-12-31' },
]

const PROVIDERS = [
  { id: SWIFT_ID, code: 'SWIFT', kind: 'COURIER', nameEn: 'Swift Courier (fictional)' },
  { id: '00000000-0000-0000-0005-000000000012', code: 'NILE', kind: 'COURIER', nameEn: 'Nile Express (fictional)', nameAr: 'نايل إكسبريس' },
]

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

describe('waterfall model', () => {
  it('keeps the API band keys as bar keys and never recomputes amounts', () => {
    const figure = toWaterfallFigure(WATERFALL_NOVEMBER)
    expect(figure.steps.map((step) => step.key)).toEqual(['fees', 'in-transit', 'banked', 'at-courier', 'exchanges', 'return-pickups', 'unexplained'])
    expect(figure.steps.map((step) => (step.kind === 'band' ? step.amountMinor : null))).toEqual(WATERFALL_NOVEMBER.bands.map((band) => band.amountMinor))
    expect(figure.bands.find((band) => band.key === 'exchanges')?.drill).toEqual({ kind: 'EXCHANGE' })
    expect(figure.bands.find((band) => band.key === 'fees')?.drill).toBeNull()
  })
})

describe('reconciliation rows', () => {
  it('groups strategies under their source, then the subtotal, the grand total last', () => {
    const rows = orderRows(RECON.rows)
    expect(rows.map((row) => row.id)).toEqual(['DTB-EGP:EXACT_REFERENCE', 'DTB-EGP:all', 'PCB-EGP:SUBSET_SUM', 'PCB-EGP:EXACT_REFERENCE', 'PCB-EGP:all', 'all:all'])
    expect(matchRate({ matchedCount: 4, lineCount: 8 })).toEqual({ ratio: '4/8', rate: '50%' })
    expect(matchRate({ matchedCount: 0, lineCount: 0 }).rate).toBeNull()
  })
})

describe('statement of account CSV', () => {
  it('escapes formula-like text, writes plain amounts and opening/closing rows', () => {
    const csv = statementCsv(SOA_SWIFT)
    expect(csv.startsWith('﻿')).toBe(true)
    const lines = csv.slice(1).split('\r\n').filter(Boolean)
    expect(lines).toHaveLength(SOA_SWIFT.lines.length + 3)
    expect(lines[1]).toContain('304123.00')
    expect(lines[3]).toContain(`"'=HYPERLINK(""http://example.invalid"")"`)
    expect(lines.at(-1)).toContain('258735.20')
    for (const line of lines) {
      for (const cell of line.match(/("([^"]|"")*"|[^,]*)(?=,|$)/g) ?? []) expect(isFormulaSafe(cell, true)).toBe(true)
    }
  })
})

describe('reports hub', () => {
  it('shows the period waterfall with its bars and switches period through the picker', async () => {
    const calls = mockApi({
      'GET /api/periods': () => PERIODS,
      'GET /api/reports/waterfall': (call) => (call.query.get('period') === '2026-11' ? WATERFALL_NOVEMBER : WATERFALL_TO_DATE),
    })
    renderPage(<ReportsPage />, { persona: 'analyst', path: '/app/reports' })
    const section = await screen.findByTestId('reports-waterfall')
    await within(section).findByRole('figure')

    const picker = screen.getByTestId('reports-waterfall-period') as HTMLSelectElement
    await waitFor(() => expect(within(picker).queryByText('November 2026')).not.toBeNull())
    expect(within(picker).queryByText('Opening')).toBeNull()
    fireEvent.change(picker, { target: { value: '2026-11' } })
    await waitFor(() => expect(calls.some((call) => call.path === '/api/reports/waterfall' && call.query.get('period') === '2026-11')).toBe(true))
    const figure = await within(section).findByRole('figure')
    await waitFor(() => expect(figure.querySelector('[data-bar="return-pickups"]')).not.toBeNull())
    expect(figure.getAttribute('data-balanced')).toBe('true')
  })

  it('shows cash at couriers by age with the exact total and opens a courier statement from a row', async () => {
    mockApi({
      'GET /api/reports/cash-at-courier-aging': () => AGING,
      'GET /api/providers': () => ({ items: PROVIDERS, page: 0, size: 100, total: 2 }),
      'GET /api/reports/statement-of-account': () => SOA_SWIFT,
    })
    const { router } = renderPage(<ReportsPage />, { persona: 'owner', path: '/app/reports?tab=aging', pattern: '/app/reports' })
    const total = await screen.findByTestId('reports-aging-total')
    expect(total.getAttribute('data-minor')).toBe('41873520')
    expect(screen.getByTestId('reports-aging-bucket-31').querySelector('[data-minor]')?.getAttribute('data-minor')).toBe('1231950')
    expect(screen.getAllByText('31+ BD').length).toBeGreaterThan(0)

    fireEvent.click(await screen.findByTestId('reports-aging-row-swift'))
    await waitFor(() => expect(router.state.location.search).toContain(`partyId=${SWIFT_ID}`))
    expect(router.state.location.search).toContain('tab=soa')
    const closing = await screen.findByTestId('reports-soa-closing')
    expect(closing.getAttribute('data-minor')).toBe('25873520')
    expect(screen.getByTestId('reports-soa-print').getAttribute('href')).toBe(`/app/reports/statement-of-account/${SWIFT_ID}/print?from=2026-11-01&to=2026-11-30`)
  })

  it('lists reconciliation status by source and strategy with k/n rates', async () => {
    mockApi({ 'GET /api/reports/reconciliation-status': () => RECON })
    renderPage(<ReportsPage />, { persona: 'treasurer', path: '/app/reports?tab=reconciliation', pattern: '/app/reports' })
    const row = await screen.findByTestId('reports-recon-row-pcb-egp-exact-reference')
    expect(within(row).getByText('4/8')).toBeTruthy()
    expect(within(row).getByText('50%')).toBeTruthy()
    expect(within(screen.getByTestId('reports-recon-row-all-all')).getByText('9/14')).toBeTruthy()
    expect(within(screen.getByTestId('reports-recon-queue')).getByText('Waiting for a checker')).toBeTruthy()
  })
})

describe('statement of account print view', () => {
  it('renders bilingual by default with the Arabic title, and switches to Arabic only', async () => {
    mockApi({
      'GET /api/reports/statement-of-account': (call) => {
        expect(call.query.get('partyId')).toBe(SWIFT_ID)
        return SOA_SWIFT
      },
      'GET /api/entities/current': () => ({ entity: { code: 'EG01', nameEn: 'Sahra Botanicals Egypt (fictional)', nameAr: 'صحراء بوتانيكالز مصر', mode: 'FINANCE_OPS' } }),
    })
    const { router } = renderPage(<StatementOfAccountPrintPage />, {
      persona: 'analyst',
      path: `/app/reports/statement-of-account/${SWIFT_ID}/print?from=2026-11-01&to=2026-11-30`,
      pattern: '/app/reports/statement-of-account/:partyId/print',
    })
    const closing = await screen.findByTestId('reports-soa-print-closing')
    expect(closing.getAttribute('data-minor')).toBe('25873520')
    const root = document.querySelector('[data-print-lang]')
    expect(root?.getAttribute('data-print-lang')).toBe('bilingual')
    expect(screen.getAllByText('كشف حساب').length).toBeGreaterThan(0)
    expect(screen.getByText('سويفت كورير')).toBeTruthy()

    await router.navigate(`/app/reports/statement-of-account/${SWIFT_ID}/print?from=2026-11-01&to=2026-11-30&lang=ar`)
    await waitFor(() => expect(document.querySelector('[data-print-lang]')?.getAttribute('data-print-lang')).toBe('ar'))
    expect(document.querySelector('[data-print-lang]')?.getAttribute('dir')).toBe('rtl')
  })
})
