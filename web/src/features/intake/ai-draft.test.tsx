// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import type { AiDraft } from '@/features/intake/api'
import { mappingResponse, NILE_DATA_GRID, NILE_DETAIL, NILE_FILE, NILE_PARTY, NILE_SUMMARY_GRID, NILE_V1_TEMPLATE, PCB_PARTY, SWIFT_PARTY } from '@/features/intake/fixtures'
import { MapperPage } from '@/features/intake/MapperPage'
import { type ApiCall, mockApi, pageOf, renderPage, stubEventSource, stubMatchMedia } from '@/features/intake/testing'
import { stubLayout } from '@/test/dom'

const RUN = 'c3f0c000-0000-4000-8000-0000000000aa'
/** What the backend converts the authored turn 2 of the hero file to. */
const AI_DSL = {"dslVersion":1,"format":"XLSX","sheet":{"name":"تفاصيل الشحنات"},"header":{"firstRow":1,"rowCount":2},"data":{"firstRow":3,"end":"LAST_ROW"},"columns":[{"field":"AWB","header":["بيانات الشحنة","رقم البوليصة"],"optional":false},{"field":"ORDER_NUMBER","header":["بيانات الشحنة","رقم الطلب"],"optional":false},{"field":"EVENT_DATE","header":["بيانات الشحنة","تاريخ التسليم"],"optional":false},{"field":"STATUS","header":["بيانات الشحنة","الحالة"],"optional":false},{"field":"COD_AMOUNT","header":["مبلغ التحصيل"],"optional":false},{"field":"DELIVERY_FEE","header":["الرسوم","الشحن"],"optional":false},{"field":"COD_FEE","header":["الرسوم","التحصيل"],"optional":false},{"field":"RETURN_FEE","header":["الرسوم","المرتجع"],"optional":false},{"field":"REFUSAL_FEE","header":["الرسوم","رفض الاستلام"],"optional":false},{"field":"VAT","header":["الإجمالي","الضريبة"],"optional":false},{"field":"NET_AMOUNT","header":["الإجمالي","الصافي"],"optional":false}],"valueMaps":{"STATUS":{"رفض الاستلام":"RETURNED_REFUSED","تم التسليم":"DELIVERED","تسليم جزئي":"PARTIALLY_DELIVERED","مرتجع - تعذر التسليم":"RETURNED_UNREACHABLE"}},"numbers":{"digits":"ARABIC_INDIC","decimalSeparator":"ARABIC","thousandsSeparator":"ARABIC","sign":"PARENTHESES"},"dates":"DMY","weightUnit":"KG","rowFilters":[{"filter":"SKIP_BLANK"}],"statement":{"STATEMENT_REF":{"source":"CELL","sheet":"ملخص","cell":"B1"},"PERIOD_START":{"source":"CELL","sheet":"ملخص","cell":"B2"},"PERIOD_END":{"source":"CELL","sheet":"ملخص","cell":"B3"}},"totals":{"LINE_COUNT":{"source":"LABELED_VALUE","sheet":"ملخص","labelColumn":"A","label":"عدد الشحنات","valueColumn":"B"},"COD_TOTAL":{"source":"LABELED_VALUE","sheet":"ملخص","labelColumn":"A","label":"إجمالي التحصيل","valueColumn":"B"},"FEES_TOTAL":{"source":"LABELED_VALUE","sheet":"ملخص","labelColumn":"A","label":"إجمالي الرسوم","valueColumn":"B"},"VAT_TOTAL":{"source":"LABELED_VALUE","sheet":"ملخص","labelColumn":"A","label":"إجمالي الضريبة","valueColumn":"B"},"NET_TOTAL":{"source":"LABELED_VALUE","sheet":"ملخص","labelColumn":"A","label":"صافي المستحق","valueColumn":"B"}}}

let restore: (() => void)[] = []
beforeAll(() => {
  restore = [stubLayout({ height: 600 }), stubMatchMedia()]
})
afterAll(() => restore.forEach((undo) => undo()))
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

/** The server of one file: `ends` is what the draft came to by the time the file is read again. */
function api(ends: AiDraft, tenantEnabled = true) {
  let asked = false
  const { template, preview } = mappingResponse('VERIFIED')
  const drafted = { ...template, source: 'AI_DRAFT', aiCorrelationId: RUN, dsl: AI_DSL }
  const landed = () => asked && ends.state === 'DRAFTED'
  return mockApi({
    'GET /api/meta/ai': () => ({ mode: 'mock', tenantEnabled, features: { templateDraft: { enabled: true, effort: 'high' } } }),
    'GET /api/parties': (call: ApiCall) => pageOf(call.query.get('kind') === 'BANK' ? [PCB_PARTY] : [SWIFT_PARTY, NILE_PARTY]),
    [`GET /api/import-files/${NILE_FILE.id}`]: () => ({
      ...NILE_DETAIL,
      aiDraft: asked ? ends : null,
      lastPreview: landed() ? { ...preview, templateId: template?.id, aiCorrelationId: RUN, bindings: [{ field: 'AWB', headerPath: ['بيانات الشحنة', 'رقم البوليصة'], cells: ['B1', 'B2'] }] } : undefined,
    }),
    [`GET /api/import-files/${NILE_FILE.id}/grid`]: (call) => (call.query.get('sheet') === 'ملخص' ? NILE_SUMMARY_GRID : NILE_DATA_GRID),
    'GET /api/templates': () => pageOf(landed() ? [NILE_V1_TEMPLATE, drafted] : [NILE_V1_TEMPLATE]),
    [`POST /api/import-files/${NILE_FILE.id}/template-draft`]: () => {
      asked = true
      return { status: 202, body: { correlationId: RUN, importFileId: NILE_FILE.id, state: 'QUEUED', attempt: 1, maxAttempts: 3 } }
    },
    'GET /api/ai/calls': () => ({ summary: null, nextCursor: null, trace: null, items: [{ id: '1', turn: 1, billed: false, costUsdMicros: null, badge: 'Hand-authored fixture', provenance: 'authored' }] }),
  })
}

const open = () => renderPage(<MapperPage />, { path: `/app/imports/${NILE_FILE.id}/map`, pattern: '/app/imports/:id/map' })

describe('draft with AI (screen 8)', () => {
  it('starts the mapper from the draft and offers it for activation without saving it again', async () => {
    stubEventSource()
    const calls = api({ correlationId: RUN, state: 'DRAFTED', attempts: 1, provenance: 'AUTHORED' })
    open()
    fireEvent.click(await screen.findByTestId('intake-ai-draft-button'))
    expect(await screen.findByTestId('ai-trace-drawer')).toBeTruthy()

    const banner = await screen.findByTestId('intake-ai-proposal-banner')
    expect(banner.closest('[data-ai-control]')).not.toBeNull()
    await waitFor(() => expect((screen.getByTestId('mapper-activate') as HTMLButtonElement).disabled).toBe(false))
    expect(screen.queryByTestId('mapper-problems')).toBeNull()
    expect(screen.getByTestId('intake-ai-oracle').textContent).toContain('summary sheet totals (ملخص)')
    await waitFor(() => expect(screen.getByTestId('intake-ai-cost').textContent).toContain('ot billed'))
    const chip = screen.getByTestId('intake-mapper-binding-chip')
    expect(chip.getAttribute('data-cells')).toBe('B1 B2')
    expect(chip.textContent).toContain('رقم البوليصة')
    // an untouched proposal is not saved again: that would make it a manual mapping
    await new Promise((resolve) => setTimeout(resolve, 1100))
    expect(calls.filter((call) => call.path.endsWith('/mapping'))).toHaveLength(0)
  })

  it('says why a draft failed and leaves the manual mapper as it is', async () => {
    stubEventSource()
    api({ correlationId: RUN, state: 'FAILED', failure: 'oracle_failed', attempts: 1 })
    open()
    fireEvent.click(await screen.findByTestId('intake-ai-draft-button'))
    expect((await screen.findByTestId('intake-ai-draft-failed')).textContent).toContain('do not add up')
    expect(screen.getByTestId('mapper-check')).toBeTruthy()
  })

  it('shows no AI control when the workspace switched AI off', async () => {
    stubEventSource()
    api({ correlationId: RUN, state: 'FAILED', attempts: 1 }, false)
    open()
    await screen.findByTestId('mapper-grid')
    expect(document.querySelector('[data-ai-control]')).toBeNull()
  })
})
