// @vitest-environment jsdom
import { act, cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { mockApi, renderPage } from '@/features/treasury/testing'
import { AiPage } from './AiPage'
import { AiAdmin, AiControl, AiModeBadge, AiTraceDrawer } from './public'
import type { AiBudgetState, AiCall, AiCalls, AiStatus } from './types'

const scope = (state: AiBudgetState) => ({ limitUsdMicros: 3_000_000, spentUsdMicros: 0, state })
const status = (over: Partial<AiStatus> = {}, state: AiBudgetState = 'OK'): AiStatus => ({
  mode: 'mock',
  model: 'claude-opus-5-5',
  fixtureSetVersion: 'abc123abc123',
  tenantEnabled: true,
  features: { templateDraft: { enabled: true, effort: 'high' }, matchSuggest: { enabled: false, effort: 'medium', batchMax: 25 } },
  budget: { month: '2026-12', state: 'OK', tenant: scope('OK'), useCases: { templateDraft: scope(state), matchSuggest: scope('OK') } },
  ...over,
})
const CALL: AiCall = {
  id: 'c1', correlationId: 'r1', useCase: 'template-draft', turn: 1, mode: 'MOCK', provenance: 'authored', badge: 'Hand-authored fixture',
  promptVersion: 'template-draft@1+sha:1a2b3c4d', fixtureSetVersion: 'abc123abc123', subjectType: 'IMPORT_FILE', subjectId: 'f1',
  requestedBy: { id: 'u1', name: 'Amir Saleh' }, requestedModel: 'claude-opus-5-5', answeredModel: null, fallback: false, effort: 'high',
  usage: { inputTokens: null, outputTokens: null, thinkingTokens: null, cacheReadTokens: null, cacheWriteTokens: null }, latencyMs: 412,
  stopReason: 'end_turn', refusalCategory: null, outcome: 'REJECTED_BY_VALIDATOR', detail: 'samples_parse', proposals: 1, accepted: 0,
  costUsdMicros: null, billed: false, createdAt: '2026-12-02T10:00:00Z',
}
const TRACE: AiCalls = {
  summary: null, nextCursor: null, items: [CALL],
  trace: {
    correlationId: 'r1', useCase: 'template-draft', subject: { type: 'IMPORT_FILE', id: 'f1' }, requestedBy: CALL.requestedBy,
    events: [
      { seq: 1, at: '2026-12-02T10:00:00Z', kind: 'PROMPT_BUILT', actor: 'SYSTEM', payload: { promptVersion: 'p' } },
      { seq: 2, at: '2026-12-02T10:00:01Z', kind: 'REJECTED', actor: 'RULE', payload: { validator: 'samples_parse', reason: 'sample_unparseable', offendingValue: '(12)' } },
    ],
  },
}
const LIST: AiCalls = {
  summary: { month: '2026-12', rows: [{ useCase: 'template-draft', mode: 'MOCK', calls: 1, accepted: 0, costUsdMicros: null }], billedUsdMicros: 0, unpricedCalls: 0, replayCalls: 1, costPerAcceptedLayoutUsdMicros: null, costPerValidSuggestionUsdMicros: null },
  items: [CALL], nextCursor: null, trace: null,
}

class SilentEventSource {
  onopen: (() => void) | null = null
  addEventListener() {}
  close() {}
}

/** Hands the page's listeners to the test. */
class ScriptedEventSource extends SilentEventSource {
  static listeners = new Map<string, (event: MessageEvent) => void>()
  addEventListener(name?: string, listener?: (event: MessageEvent) => void) {
    if (name && listener) ScriptedEventSource.listeners.set(name, listener)
  }
}

beforeAll(() => vi.stubGlobal('EventSource', SilentEventSource))
afterEach(cleanup)

const surface = (
  <>
    <p data-testid="ready">{'x'}</p>
    <AiModeBadge />
    <AiAdmin permission="ai:read">{'admin link'}</AiAdmin>
    <AiControl feature="templateDraft">{({ disabled }) => <button data-testid="draft">{disabled ? 'blocked' : 'draft'}</button>}</AiControl>
    <AiControl feature="matchSuggest">
      <button data-testid="suggest">{'suggest'}</button>
    </AiControl>
  </>
)

describe('ai surface', () => {
  it('leaves no marker with the global mode off, and asks once', async () => {
    const calls = mockApi({ 'GET /api/meta/ai': () => ({ mode: 'off' }) })
    renderPage(surface)
    await waitFor(() => expect(calls).toHaveLength(1))
    expect(document.querySelector('[data-ai-control],[data-ai-admin]')).toBeNull()
  })

  it('shows only the switched-on feature', async () => {
    mockApi({ 'GET /api/meta/ai': () => status() })
    renderPage(surface)
    expect((await screen.findByTestId('draft')).textContent).toBe('draft')
    expect(screen.queryByTestId('suggest')).toBeNull()
    expect(screen.getByTestId('ai-mode-badge').textContent).toBe('AI: demo replay')
  })

  it('keeps the admin UI but no control when the workspace switch is off', async () => {
    mockApi({ 'GET /api/meta/ai': () => status({ tenantEnabled: false }) })
    renderPage(surface)
    await screen.findByText('admin link')
    expect(document.querySelector('[data-ai-control]')).toBeNull()
  })

  it('disables a control with a notice when the budget is used up', async () => {
    mockApi({ 'GET /api/meta/ai': () => status({ mode: 'live' }, 'EXHAUSTED') })
    renderPage(surface)
    expect((await screen.findByTestId('draft')).textContent).toBe('blocked')
    expect(screen.getByTestId('draft').closest('fieldset')?.disabled).toBe(true)
    expect(screen.getByTestId('ai-budget-notice').textContent).toContain('manual path')
  })
})

describe('trace and screen 43', () => {
  it('strikes a rejection through and never claims a model for a fixture', async () => {
    mockApi({ 'GET /api/ai/calls': () => TRACE })
    renderPage(<AiTraceDrawer correlationId="r1" onClose={() => undefined} reasonLabel={(reason) => (reason === 'sample_unparseable' ? 'A sample does not parse' : undefined)} />)
    const events = await screen.findAllByTestId('ai-trace-event')
    expect(events.map((event) => event.dataset.kind)).toEqual(['PROMPT_BUILT', 'REJECTED'])
    expect(events[1].dataset.rejected).toBe('true')
    expect(events[1].querySelector('del')?.textContent).toBe('samples_parse · A sample does not parse · (12)')
    const call = within(screen.getByTestId('ai-trace-call'))
    expect(call.getByText('Hand-authored fixture')).toBeTruthy()
    expect(call.getByText('No model answered')).toBeTruthy()
    expect(call.getByText('Not billed (replay)')).toBeTruthy()
  })

  it('reads a new event through the scoped GET, because the stream only announces it', async () => {
    vi.stubGlobal('EventSource', ScriptedEventSource)
    let events = TRACE.trace!.events.slice(0, 1)
    const calls = mockApi({ 'GET /api/ai/calls': () => ({ ...TRACE, trace: { ...TRACE.trace!, events } }) })
    renderPage(<AiTraceDrawer correlationId="r1" onClose={() => undefined} />)
    expect(await screen.findAllByTestId('ai-trace-event')).toHaveLength(1)
    const before = calls.length
    const announce = (correlationId: string) =>
      act(() => ScriptedEventSource.listeners.get('ai.trace')?.(new MessageEvent('ai.trace', { data: JSON.stringify({ correlationId, seq: 2, kind: 'REJECTED' }) })))
    announce('somebody-else')
    expect(calls).toHaveLength(before)
    events = TRACE.trace!.events
    announce('r1')
    await waitFor(() => expect(screen.getAllByTestId('ai-trace-event')).toHaveLength(2))
    vi.stubGlobal('EventSource', SilentEventSource)
  })

  it('shows an unknown bill as unknown', async () => {
    mockApi({
      'GET /api/meta/ai': () => status({ mode: 'live' }),
      'GET /api/ai/calls': () => ({ ...LIST, summary: { ...LIST.summary!, billedUsdMicros: null, unpricedCalls: 2 } }),
    })
    renderPage(<AiPage />, { persona: 'admin' })
    fireEvent.mouseDown(await screen.findByTestId('ai-tab-usage'), { button: 0 })
    const billed = await screen.findByTestId('ai-usage-billed')
    expect(billed.textContent).toContain('2 live calls have no known cost')
    expect(billed.textContent).not.toContain('$')
  })

  it('switches the workspace off as an admin and shows the usage without inventing a cost', async () => {
    let enabled = true
    const calls = mockApi({
      'GET /api/meta/ai': () => status({ tenantEnabled: enabled }),
      'GET /api/ai/calls': () => LIST,
      'PUT /api/ai/settings': (call) => {
        enabled = (call.body as { tenantEnabled: boolean }).tenantEnabled
        return status({ tenantEnabled: enabled })
      },
    })
    renderPage(<AiPage />, { persona: 'admin' })
    const toggle = await screen.findByTestId('ai-tenant-switch')
    expect(screen.getByTestId('ai-budget-meter').textContent).toBe('Replay mode: no spend')
    fireEvent.mouseDown(screen.getByTestId('ai-tab-usage'), { button: 0 })
    expect((await screen.findByTestId('ai-usage-summary')).textContent).toContain('no live call yet')
    fireEvent.click(toggle)
    await waitFor(() => expect(calls.some((call) => call.method === 'PUT')).toBe(true))
    await waitFor(() => expect(screen.getByTestId('ai-tenant-switch').getAttribute('aria-checked')).toBe('false'))
  })
})
