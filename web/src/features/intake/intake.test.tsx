// @vitest-environment jsdom
import { act, cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import {
  mappingResponse,
  NILE_DATA_GRID,
  NILE_DETAIL,
  NILE_FILE,
  NILE_PARTY,
  NILE_SETTLEMENT,
  NILE_STATEMENT,
  NILE_STATEMENT_DETAIL,
  NILE_SUMMARY_GRID,
  NILE_V1_TEMPLATE,
  PCB_PARTY,
  SWIFT_DIFF,
  SWIFT_FILE,
  SWIFT_PARTY,
  SWIFT_REV2,
} from '@/features/intake/fixtures'
import { ImportsPage } from '@/features/intake/ImportsPage'
import { MapperPage } from '@/features/intake/MapperPage'
import { StatementPage } from '@/features/intake/StatementPage'
import { type ApiCall, mockApi, pageOf, renderPage, stubEventSource, stubMatchMedia } from '@/features/intake/testing'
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
  vi.useRealTimers()
})

const PARTY_ROUTES = {
  'GET /api/parties': (call: ApiCall) => pageOf(call.query.get('kind') === 'BANK' ? [PCB_PARTY] : [SWIFT_PARTY, NILE_PARTY]),
}

describe('import center (screen 7)', () => {
  it('lists files with their state, the oracle badge and the way to the mapper', async () => {
    stubEventSource()
    mockApi({ ...PARTY_ROUTES, 'GET /api/import-files': () => pageOf([NILE_FILE, SWIFT_FILE]) })
    renderPage(<ImportsPage />, { path: '/app/imports' })

    const unmapped = await screen.findByTestId(`imports-state-${NILE_FILE.id}`)
    expect((unmapped).getAttribute('data-tone')).toBe('negative')
    expect((unmapped).getAttribute('data-state')).toBe('NEEDS_MAPPING')
    expect((screen.getByTestId(`imports-oracle-${SWIFT_FILE.id}`)).textContent).toContain('Summary totals match')
    expect((screen.getByTestId(`imports-map-${NILE_FILE.id}`)).getAttribute('href')).toBe(`/app/imports/${NILE_FILE.id}/map`)
    expect((screen.getByTestId(`imports-row-${SWIFT_FILE.id}`)).textContent).toContain('Swift Courier (fictional)')
    expect(document.querySelector('[data-ai-control]')).toBeNull()
  })

  it('uploads with an Idempotency-Key and the chosen hints, and says when the file was already imported', async () => {
    stubEventSource()
    let uploads = 0
    const calls = mockApi({
      ...PARTY_ROUTES,
      'GET /api/import-files': () => pageOf([SWIFT_FILE]),
      'POST /api/import-files': () => {
        uploads += 1
        return { status: 200, body: { file: SWIFT_FILE, duplicateOf: SWIFT_FILE.id } }
      },
    })
    renderPage(<ImportsPage />, { path: '/app/imports' })
    await screen.findByTestId(`imports-row-${SWIFT_FILE.id}`)

    fireEvent.change(screen.getByTestId('imports-upload-kind'), { target: { value: 'REMITTANCE' } })
    const file = new File(['Statement No,AWB\n'], 'swift-statement-2026-10.csv', { type: 'text/csv' })
    fireEvent.change(screen.getByTestId('imports-upload-input'), { target: { files: [file] } })

    const notice = await screen.findByTestId('imports-duplicate-notice')
    expect((notice).textContent).toMatch(/already imported/i)
    expect(uploads).toBe(1)
    const post = calls.find((call) => call.method === 'POST')!
    expect(post.headers['idempotency-key']).toMatch(/^[0-9a-f-]{36}$/)
    expect(post.query.get('kind')).toBe('REMITTANCE')
    expect(Array.from((screen.getByTestId('imports-upload-kind') as HTMLSelectElement).options).map((o) => o.value)).toContain('CASH_COUNT')
    expect(post.body).toBeInstanceOf(FormData)
    expect((post.body as FormData).get('file')).toBeInstanceOf(File)
    expect(screen.getByTestId(`imports-row-${SWIFT_FILE.id}`)).toBeTruthy()
  })

  it('moves a file through the pipeline from SSE progress events', async () => {
    const sse = stubEventSource()
    const uploaded = { ...NILE_FILE, id: 'a1f0c000-0000-4000-8000-000000000077', state: 'UPLOADED' as const, fileName: 'pcb-2026-11.xlsx' }
    mockApi({ ...PARTY_ROUTES, 'GET /api/import-files': () => pageOf([uploaded]) })
    renderPage(<ImportsPage />, { path: '/app/imports' })
    expect((await screen.findByTestId(`imports-state-${uploaded.id}`)).getAttribute('data-state')).toBe('UPLOADED')

    await waitFor(() => expect(sse.sources.length).toBeGreaterThan(0))
    expect(sse.sources[0].url).toContain('topics=ingestion')
    act(() => sse.emit('ingestion.file', { fileId: uploaded.id, state: 'PARSED', step: 'PARSE', progress: 60 }))
    await waitFor(() => expect((screen.getByTestId(`imports-state-${uploaded.id}`)).getAttribute('data-state')).toBe('PARSED'))
    expect((screen.getByTestId(`imports-row-${uploaded.id}`)).textContent).toContain('Parse · 60%')
  })
})

/** The mapper's API: the file, its two sheets, the parties, the templates; POST mapping answers `outcome`. */
function mapperApi(outcome: 'VERIFIED' | 'UNVERIFIED' | 'REJECTED' = 'VERIFIED') {
  let posts = 0
  const calls = mockApi({
    ...PARTY_ROUTES,
    [`GET /api/import-files/${NILE_FILE.id}`]: () => NILE_DETAIL,
    [`GET /api/import-files/${NILE_FILE.id}/grid`]: (call) => (call.query.get('sheet') === 'ملخص' ? NILE_SUMMARY_GRID : NILE_DATA_GRID),
    'GET /api/templates': () => pageOf([NILE_V1_TEMPLATE]),
    [`POST /api/import-files/${NILE_FILE.id}/mapping`]: () => {
      posts += 1
      return { status: posts === 1 ? 201 : 200, body: mappingResponse(outcome, posts) }
    },
    'POST /api/templates/c3f0c000-0000-4000-8000-000000000099/activate': () => ({ body: { ...mappingResponse(outcome).template, state: 'ACTIVE', version: 3 }, etag: '"3"' }),
  })
  return calls
}

async function mapNileLayout() {
  const grid = await screen.findByTestId('mapper-grid')
  for (const row of [0, 1]) fireEvent.click(grid.querySelector(`[data-pos="${row}:-1"]`)!)
  const fields = ['AWB', 'ORDER_NUMBER', 'EVENT_DATE', 'STATUS', 'COD_AMOUNT', 'DELIVERY_FEE', 'COD_FEE', 'RETURN_FEE', 'REFUSAL_FEE', 'VAT', 'NET_AMOUNT']
  fields.forEach((field, index) => {
    const header = grid.querySelector(`[data-pos="-1:${index + 1}"]`)!
    fireEvent.click(header)
    fireEvent.change(screen.getByTestId('mapper-field'), { target: { value: field } })
    expect((header).getAttribute('data-mapped')).toBe('true')
  })
  fireEvent.change(screen.getByTestId('mapper-date-format'), { target: { value: 'DMY' } })
  fireEvent.change(screen.getByTestId('mapper-digit-set'), { target: { value: 'ARABIC_INDIC' } })
  fireEvent.change(screen.getByTestId('mapper-sign-convention'), { target: { value: 'PARENTHESES' } })
  fireEvent.change(screen.getByTestId('mapper-summary-sheet'), { target: { value: 'ملخص' } })
  const cells = { 'statement-ref': 'B1', 'period-start': 'B2', 'period-end': 'B3', 'line-count': 'B4', 'cod-total': 'B5', 'fees-total': 'B6', 'vat-total': 'B7', 'net-total': 'B8' }
  for (const [key, ref] of Object.entries(cells)) fireEvent.change(screen.getByTestId(`mapper-summary-${key}`), { target: { value: ref } })
}

describe('template mapper (screen 8)', () => {
  it('shows the baseline failure in red, maps the Nile layout, checks it and activates with If-Match', async () => {
    stubEventSource()
    const calls = mapperApi('VERIFIED')
    renderPage(<MapperPage />, { path: `/app/imports/${NILE_FILE.id}/map`, pattern: '/app/imports/:id/map' })

    expect((await screen.findByTestId('mapper-baseline')).getAttribute('data-tone')).toBe('negative')
    expect((screen.getByTestId('mapper-oracle')).getAttribute('data-state')).toBe('NOT_RUN')
    expect((screen.getByTestId('mapper-counterparty') as HTMLSelectElement).value).toBe(NILE_PARTY.id)
    fireEvent.click(screen.getByTestId('mapper-live'))
    await mapNileLayout()

    // Formats follow the mapped columns; the value map of the old layout fills in the Arabic status texts.
    expect((screen.getByTestId('mapper-decimal-separator') as HTMLSelectElement).value).toBe('ARABIC')
    expect((screen.getByTestId('mapper-thousands-separator') as HTMLSelectElement).value).toBe('ARABIC')
    await waitFor(() => expect((screen.getByTestId('mapper-summary-value-net-total')).textContent).toContain('١٬٠٩١٫١١'))
    expect(screen.queryByTestId('mapper-problems')).toBeNull()
    expect((screen.getByTestId('mapper-activate') as HTMLButtonElement).disabled).toBe(true)

    fireEvent.click(screen.getByTestId('mapper-check'))
    await waitFor(() => expect((screen.getByTestId('mapper-oracle')).getAttribute('data-state')).toBe('PASSED'))
    const post = calls.find((call) => call.method === 'POST' && call.path.endsWith('/mapping'))!
    const body = post.body as { kind: string; counterpartyPartyId: string; dsl: Record<string, unknown> }
    expect(body.kind).toBe('REMITTANCE')
    expect(body.counterpartyPartyId).toBe(NILE_PARTY.id)
    expect(body.dsl).toMatchObject({
      format: 'XLSX',
      header: { firstRow: 1, rowCount: 2 },
      data: { firstRow: 3 },
      dates: 'DMY',
      numbers: { digits: 'ARABIC_INDIC', decimalSeparator: 'ARABIC', thousandsSeparator: 'ARABIC', sign: 'PARENTHESES' },
      valueMaps: { STATUS: { 'تم التسليم': 'DELIVERED', 'رفض الاستلام': 'RETURNED_REFUSED' } },
      statement: { STATEMENT_REF: { source: 'CELL', sheet: 'ملخص', cell: 'B1' } },
      totals: { NET_TOTAL: { source: 'CELL', sheet: 'ملخص', cell: 'B8' } },
    })
    expect(within(screen.getByTestId('mapper-totals')).getAllByText('Match')).toHaveLength(3)

    const activate = screen.getByTestId('mapper-activate')
    await waitFor(() => expect((activate as HTMLButtonElement).disabled).toBe(false))
    fireEvent.click(activate)
    await screen.findByTestId('mapper-activated')
    const activation = calls.find((call) => call.path.endsWith('/activate'))!
    expect(activation.headers['if-match']).toBe('"1"')
    expect(document.querySelector('[data-ai-control]')).toBeNull()
  })

  it('keeps Activate disabled when the oracle fails, and after the mapping changes', async () => {
    stubEventSource()
    mapperApi('REJECTED')
    renderPage(<MapperPage />, { path: `/app/imports/${NILE_FILE.id}/map`, pattern: '/app/imports/:id/map' })
    await screen.findByTestId('mapper-grid')
    fireEvent.click(screen.getByTestId('mapper-live'))
    await mapNileLayout()
    fireEvent.click(screen.getByTestId('mapper-check'))
    await waitFor(() => expect((screen.getByTestId('mapper-oracle')).getAttribute('data-state')).toBe('FAILED'))
    expect((screen.getByTestId('mapper-oracle')).getAttribute('data-tone')).toBe('negative')
    expect((screen.getByTestId('mapper-activate') as HTMLButtonElement).disabled).toBe(true)
  })

  it('checks again by itself a moment after a change (live preview), one request at a time', async () => {
    stubEventSource()
    const calls = mapperApi('VERIFIED')
    renderPage(<MapperPage />, { path: `/app/imports/${NILE_FILE.id}/map`, pattern: '/app/imports/:id/map' })
    await mapNileLayout()
    await waitFor(() => expect((screen.getByTestId('mapper-oracle')).getAttribute('data-state')).toBe('PASSED'), { timeout: 3000 })
    const posts = calls.filter((call) => call.path.endsWith('/mapping'))
    expect(posts.length).toBe(1)
    // A second change reuses the draft the first check created.
    fireEvent.change(screen.getByTestId('mapper-name'), { target: { value: 'Nile Express V2' } })
    await waitFor(() => expect(calls.filter((call) => call.path.endsWith('/mapping')).length).toBe(2), { timeout: 3000 })
    const second = calls.filter((call) => call.path.endsWith('/mapping'))[1].body as { draftTemplateId?: string }
    expect(second.draftTemplateId).toBe('c3f0c000-0000-4000-8000-000000000099')
  })
})

describe('statement detail (screen 9)', () => {
  it('shows the failed fee checks with expected and charged amounts', async () => {
    mockApi({
      ...PARTY_ROUTES,
      [`GET /api/statements/${NILE_STATEMENT.id}`]: () => NILE_STATEMENT_DETAIL,
      [`GET /api/statements/${NILE_STATEMENT.id}/settlement`]: () => NILE_SETTLEMENT,
      'GET /api/statements': () => pageOf([NILE_STATEMENT]),
    })
    renderPage(<StatementPage />, { path: `/app/statements/${NILE_STATEMENT.id}`, pattern: '/app/statements/:id' })
    const expected = await screen.findByTestId('statement-fee-expected-ne26112601-delivery')
    expect((expected).getAttribute('data-minor')).toBe('4000')
    expect((screen.getByTestId('statement-fee-charged-ne26112601-delivery')).getAttribute('data-minor')).toBe('5500')
    expect(screen.queryByTestId('statement-fee-expected-ne26112601-cod-collection')).toBeNull()
    expect((screen.getByTestId('statement-state')).getAttribute('data-state')).toBe('POSTED')
    expect(screen.queryByTestId('statement-diff')).toBeNull()
  })

  it('lists the changed AWBs of a revision in the diff view', async () => {
    mockApi({
      ...PARTY_ROUTES,
      [`GET /api/statements/${SWIFT_REV2.id}`]: () => ({ statement: SWIFT_REV2, lines: { items: [] }, declaredTotals: {}, computedTotals: {} }),
      [`GET /api/statements/${SWIFT_REV2.id}/settlement`]: () => ({ ...NILE_SETTLEMENT, lines: { items: [] } }),
      [`GET /api/statements/${SWIFT_REV2.id}/diff`]: () => SWIFT_DIFF,
      'GET /api/statements': () => pageOf([SWIFT_REV2, SWIFT_DIFF.previous!]),
    })
    renderPage(<StatementPage />, { path: `/app/statements/${SWIFT_REV2.id}`, pattern: '/app/statements/:id' })
    const diff = await screen.findByTestId('statement-diff')
    await waitFor(() => expect(diff.querySelectorAll('[data-testid^="statement-diff-row-"]')).toHaveLength(4))
    expect((within(diff).getByTestId('statement-diff-row-sw40320999')).getAttribute('data-change')).toBe('ADDED')
    expect((within(diff).getByTestId('statement-diff-summary')).textContent).toContain('1 added · 0 removed · 3 changed')
  })
})
