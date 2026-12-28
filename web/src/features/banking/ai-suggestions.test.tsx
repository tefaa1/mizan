// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, beforeEach, expect, it, vi } from 'vitest'
import { stubLayout } from '@/test/dom'
import type { AiSuggestion, BankLineDto } from './api'
import { AMBIGUOUS_GROUP, GROUP_AMBIGUOUS, GROUP_MANUAL, LEFTOVER_CANDIDATES, LINE_AMBIGUOUS, LINE_LEFTOVER, LINES, manualGroup, PCB } from './fixtures'
import { cursorOf, FakeEventSource, mockApi, pageOf, renderPage, stubMatchMedia } from './testing'
import { markQuotes } from './workbench-model'
import { WorkbenchPage } from './WorkbenchPage'

let restore: (() => void)[] = []
beforeAll(() => {
  restore = [stubLayout({ height: 480 }), stubMatchMedia()]
})
afterAll(() => restore.forEach((undo) => undo()))
beforeEach(() => FakeEventSource.install())
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const RUN = '7e000000-0000-4000-8000-000000000001'
const ON = {
  mode: 'mock',
  tenantEnabled: true,
  features: { matchSuggest: { enabled: true, effort: 'medium', batchMax: 25 } },
  budget: { month: '2026-12', state: 'OK', tenant: {}, useCases: {} },
}

const base = { correlationId: RUN, provenance: 'authored', badge: 'Hand-authored fixture' }
const explanation = (statementRef: string, amountMinor: number) => ({
  template: 'COUNTERPARTY_ALIAS',
  items: [{ statementRef, openMinor: amountMinor }],
  bankMinor: amountMinor,
  differenceMinor: 0,
  toleranceMinor: 100,
  currency: 'EGP',
})
const VALID: AiSuggestion = {
  ...base,
  state: 'VALID',
  evidence: [{ source: 'NARRATION', quote: 'نيل اكسبرس', start: 14, end: 24 }],
  explanation: explanation('NE-20261101', 532_524),
}
const REFUSED: AiSuggestion = {
  ...base,
  state: 'REJECTED',
  reason: 'ambiguous_by_amount',
  reasonParams: { solutions: [['NE-20261115'], ['NE-20261118']] },
  explanation: explanation('NE-20261115', 2_830_938),
}

function routes(status: unknown, suggestions: Record<string, AiSuggestion> = {}, extra = {}) {
  const lines: BankLineDto[] = LINES.map((line) => ({ ...line, aiSuggestion: suggestions[line.id ?? ''] }))
  return {
    'GET /api/meta/ai': () => status,
    'GET /api/money-accounts': () => pageOf([PCB]),
    'GET /api/bank-lines': (call: { query: URLSearchParams }) =>
      cursorOf(call.query.get('leftover') === 'true' ? lines.filter((line) => [LINE_LEFTOVER, LINE_AMBIGUOUS].includes(line.id ?? '')) : lines),
    'GET /api/ai/calls': () => ({ status: 404, body: { status: 404, code: 'trace_not_found', title: 'Not found' } }),
    [`GET /api/match-groups/${GROUP_AMBIGUOUS}`]: () => AMBIGUOUS_GROUP,
    [`GET /api/bank-lines/${LINE_LEFTOVER}/candidates`]: () => LEFTOVER_CANDIDATES,
    ...extra,
  }
}

const open = () => renderPage(<WorkbenchPage />, { persona: 'analyst', path: '/app/workbench' })

it('sends the chosen leftovers and opens the trace', async () => {
  const calls = mockApi(routes(ON, {}, { 'POST /api/bank-lines/suggest-matches': () => ({ status: 202, body: { correlationId: RUN } }) }))
  open()
  fireEvent.click(await screen.findByTestId('workbench-filter-leftover'))
  const button = (await screen.findByTestId('banking-ai-suggest-button')) as HTMLButtonElement
  expect(button.disabled).toBe(true)
  expect(button.closest('[data-ai-control]')).toBeTruthy()

  fireEvent.click(await screen.findByTestId(`banking-ai-select-${LINE_LEFTOVER}`))
  await waitFor(() => expect(button.disabled).toBe(false))
  fireEvent.click(button)

  await screen.findByTestId('ai-trace-drawer')
  const post = calls.find((call) => call.method === 'POST')
  expect(post?.body).toEqual({ bankLineIds: [LINE_LEFTOVER] })
})

it('shows the verdicts with their quotes, numbers and reasons', async () => {
  mockApi(routes(ON, { [LINE_LEFTOVER]: VALID, [LINE_AMBIGUOUS]: REFUSED }))
  open()
  const rows = await screen.findAllByTestId('banking-ai-suggestion')
  expect(rows.map((row) => row.dataset.state)).toEqual(['rejected', 'valid'])
  expect(within(rows[1]).getByTestId('banking-ai-evidence').querySelector('mark')?.textContent).toBe('نيل اكسبرس')
  expect(within(rows[1]).getByTestId('ai-badge').textContent).toBe('Hand-authored fixture')
  expect(within(rows[0]).getByTestId('banking-ai-explanation').tagName).toBe('DEL')
  expect(within(rows[0]).getByTestId('banking-ai-rejection').textContent).toContain('NE-20261115, NE-20261118')
})

it('shows no AI control when the workspace switch is off, but keeps records', async () => {
  mockApi(routes({ ...ON, tenantEnabled: false }, { [LINE_LEFTOVER]: { ...VALID, state: 'SUPERSEDED' }, [LINE_AMBIGUOUS]: REFUSED }))
  open()
  fireEvent.click(await screen.findByTestId('workbench-filter-leftover'))
  const rows = await screen.findAllByTestId('banking-ai-suggestion')
  expect(rows.map((row) => row.dataset.state)).toEqual(['superseded'])
  expect(document.querySelector('[data-ai-control]')).toBeNull()
})

it('tells the checker who asked for an AI proposal', async () => {
  const group = manualGroup({ actorKind: 'AI' })
  mockApi(
    routes(ON, {}, {
      'POST /api/match-groups/claim-next': () => group,
      [`GET /api/match-groups/${GROUP_MANUAL}`]: () => group,
      [`GET /api/approval-requests/${group.approvalRequestId}`]: () => ({ id: group.approvalRequestId, makerName: 'Amir Saleh' }),
    }),
  )
  renderPage(<WorkbenchPage />, { persona: 'finance_manager', path: '/app/workbench' })
  fireEvent.click(await screen.findByTestId('workbench-claim-next'))
  await waitFor(() => expect(screen.getByTestId('banking-ai-proposal-chip').textContent).toBe('AI suggestion · requested by Amir Saleh'))
})

it('marks quotes over Arabic-Indic digits', () => {
  const parts = markQuotes('عن ١٨-١٩ نوفمبر و٢٦-٣٠ نوفمبر', [
    { source: 'NARRATION', quote: '26-30 نوفمبر' },
    { source: 'NARRATION', quote: '18-19 نوفمبر' },
  ])
  expect(parts.filter((part) => part.marked).map((part) => part.text)).toEqual(['١٨-١٩ نوفمبر', '٢٦-٣٠ نوفمبر'])
  expect(parts.map((part) => part.text).join('')).toBe('عن ١٨-١٩ نوفمبر و٢٦-٣٠ نوفمبر')
})
