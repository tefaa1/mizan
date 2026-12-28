// @vitest-environment jsdom
import { act, cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import type { ProofJson } from '@/features/proof/proof-model'
import { ProofPage } from '@/features/proof/ProofPage'
import { readRushSnapshot, readRushSummary } from '@/features/proof/rush-model'
import { mockApi, renderPage, stubMatchMedia } from '@/features/reports/testing'

const STAMP = { commit: 'abc1234', date: '2026-12-20T10:00:00Z', cpuModel: 'Test CPU' }
const SUMMARY = { durationSeconds: 41, postings: 9000, postingsPerSecond: 219, numberingLagMaxSeconds: 2, chainerLagMaxSeconds: 4, invariantViolationsMax: 0, failedWebhooks: 0, deadJobs: 1, failedEvents: 2, pass: true }

/** Shapes only: these numbers are test data, not measurements. */
const R3: ProofJson = {
  stamp: { generated: true, commit: 'abc1234', date: '2026-12-20T10:00:00Z', java: '25' },
  tourMatrix: { source: 'e2e/artifacts/tour-matrix.json', stamp: STAMP, runs: [{ tour: 'r1', aiMode: 'off', passed: 1, total: 1, aiCallRows: 0, aiControls: 0 }] },
  benchmarks: {
    source: 'proof/bench/test.json',
    stamp: { ...STAMP, quiet: true, dataset: 'demo seed' },
    items: [
      { id: 'clone', label: 'Sandbox clone', target: '<= 10 s', unit: 's', measured: 1.5, statistic: 'max of 10', samples: 10, atTargetScale: true, pass: true },
      { id: 'cockpit', label: 'Cockpit', target: 'p95 <= 1 s', unit: 's', measured: 0.1, statistic: 'p95', samples: 100, atTargetScale: false, pass: null },
      { id: 'csv-200k', label: 'CSV', target: '<= 15 s', unit: 's', measured: null, pass: null, missing: 'not measured' },
    ],
  },
  rush: { source: 'proof/bench/test.json#rush', stamp: { ...STAMP, quiet: true }, profile: 'tour', summary: SUMMARY },
  detectors: {
    source: 'detector-eval.json',
    stamp: STAMP,
    label: 'synthetic, held-out',
    types: [{ type: 'FEE_OVERCHARGE', recall: { k: 38, n: 40, wilson95: [0.835, 0.986] }, precision: { k: 38, n: 38, wilson95: [0.908, 1] } }],
    hardClass: [{ id: 'overcharge-just-above-tolerance', recall: { k: 6, n: 10, wilson95: [0.313, 0.832] } }],
  },
  forecast: {
    source: 'proof/bench/test.json#forecast',
    stamp: STAMP,
    label: 'simulation: generated history, not client data',
    scope: 'inflows only',
    backtests: 4,
    horizons: [{ weeks: '1', wapeBp: 1250, biasBp: -300, coverageBp: 7500, n: 4 }],
  },
  aiEvals: { status: 'no-live-run', items: [], replay: { source: 'eval-replay.json', stamp: STAMP, cases: 9, byProvenance: { authored: 9 }, verdictRegressions: 0 } },
  aiSpend: { source: 'eval/results/*.json', liveUsd: 0, liveCalls: 0, costPerOnboardedLayoutUsd: null, costPerCorrectSuggestionUsd: null },
}

class FakeEventSource extends EventTarget {
  static last: FakeEventSource | null = null
  onopen: (() => void) | null = null
  onerror: (() => void) | null = null
  readonly url: string
  constructor(url: string) {
    super()
    this.url = url
    FakeEventSource.last = this
  }
  close() {}
  send(name: string, data: unknown) {
    act(() => {
      this.dispatchEvent(new MessageEvent(name, { data: JSON.stringify(data) }))
    })
  }
}

let restoreMedia: () => void
beforeAll(() => {
  restoreMedia = stubMatchMedia()
})
afterAll(() => restoreMedia())
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  FakeEventSource.last = null
})

const signedOut = () => ({ status: 401, body: { title: 'Unauthorized', status: 401, code: 'unauthenticated' } })

describe('rush model', () => {
  it('reads either naming of the summary and nothing else as a run', () => {
    expect(readRushSummary({ summary: SUMMARY })?.numberingLagMaxSeconds).toBe(2)
    expect(readRushSummary({ numberingLagMaxS: 3, durationS: 9 })).toMatchObject({ numberingLagMaxSeconds: 3, durationSeconds: 9, pass: null })
    expect(readRushSummary({})).toBeNull()
    expect(readRushSnapshot({ state: 'NONE' }).state).toBe('NONE')
  })
})

describe('proof page, R3 sections', () => {
  it('shows every section with its artifact, stamp and label', async () => {
    mockApi({ 'GET /proof/proof.json': () => R3, 'GET /api/invariants': signedOut })
    renderPage(<ProofPage />, { path: '/proof' })
    const bench = await screen.findByTestId('proof-benchmarks')
    expect(bench.textContent).toContain('abc1234')
    expect(screen.getByTestId('proof-benchmark-clone').getAttribute('data-pass')).toBe('true')
    expect(screen.getByTestId('proof-benchmark-cockpit').hasAttribute('data-pass')).toBe(false)
    expect(screen.getByTestId('proof-benchmark-cockpit').textContent).toContain('No verdict')
    expect(screen.getByTestId('proof-benchmark-csv-200k').textContent).toContain('missing')
    expect(screen.getByTestId('proof-tour-r1-off').textContent).toContain('1 / 1')
    expect(screen.getByTestId('proof-detectors').textContent).toContain('synthetic, held-out')
    expect(screen.getByTestId('proof-detector-fee-overcharge').textContent).toContain('38 / 40 (83.5% to 98.6%)')
    expect(screen.getByTestId('proof-detector-hard-overcharge-just-above-tolerance').textContent).toContain('6 / 10')
    expect(screen.getByTestId('proof-forecast').textContent).toContain('simulation: generated history, not client data. inflows only, 4 backtests')
    expect(screen.getByTestId('proof-ai-evals').textContent).toContain('No live model run recorded yet')
    expect(screen.getByTestId('proof-ai-spend-mock-excluded').textContent).toContain('not billed and are excluded')
    expect(screen.getByTestId('proof-ai-spend').textContent).not.toContain('$')
    expect(screen.queryByTestId('proof-rush-start')).toBeNull()
    expect(document.querySelector('[data-ai-control],[data-ai-admin]')).toBeNull()
  })

  it('never shows a pass for a contended run', async () => {
    const contended = { ...R3, benchmarks: { ...R3.benchmarks!, stamp: { ...STAMP, quiet: false } }, rush: { ...R3.rush!, stamp: { ...STAMP, quiet: false } } }
    mockApi({ 'GET /proof/proof.json': () => contended, 'GET /api/invariants': signedOut })
    renderPage(<ProofPage />, { path: '/proof' })
    const bench = await screen.findByTestId('proof-benchmarks')
    expect(within(bench).queryByText('Pass')).toBeNull()
    expect(within(screen.getByTestId('proof-rush-artifact')).queryByText('Pass')).toBeNull()
  })

  it('shows missing, never a number, when no R3 artifact exists', async () => {
    mockApi({ 'GET /proof/proof.json': () => ({ stamp: R3.stamp }), 'GET /api/invariants': signedOut })
    renderPage(<ProofPage />, { path: '/proof' })
    for (const id of ['proof-tour-matrix', 'proof-benchmarks', 'proof-rush-artifact', 'proof-detectors', 'proof-forecast', 'proof-ai-replay']) {
      expect((await screen.findByTestId(id)).querySelector('[data-missing]'), id).not.toBeNull()
    }
  })

  it('runs the rush in the own sandbox and follows it over SSE', async () => {
    vi.stubGlobal('EventSource', FakeEventSource)
    const calls = mockApi({
      'GET /proof/proof.json': () => R3,
      'GET /api/invariants': () => [{ check: 'journals_balance', description: 'Every journal balances', violations: 0 }],
      'POST /api/demo/month-end-rush': () => ({ status: 202, body: { runId: 'r', profile: 'tour', orders: 1, files: 2 } }),
    })
    renderPage(<ProofPage />, { path: '/proof' })
    await waitFor(() => expect(FakeEventSource.last?.url).toBe('/api/events?topics=rush'))
    FakeEventSource.last?.send('rush.snapshot', { state: 'NONE' })
    fireEvent.click(screen.getByTestId('proof-rush-start'))
    await screen.findByTestId('proof-rush-progress')
    expect(calls.some((call) => call.method === 'POST' && call.path === '/api/demo/month-end-rush')).toBe(true)
    FakeEventSource.last?.send('rush.progress', { runId: 'r', phase: 'POSTING', submitted: 20, processed: 5, postings: 12, numberingLagSeconds: 1, chainerLagSeconds: 2, invariantViolations: 0 })
    expect(screen.getByTestId('proof-rush-progress').textContent).toContain('5 of 20')
    const before = calls.filter((call) => call.path === '/api/invariants').length
    FakeEventSource.last?.send('rush.completed', { runId: 'r', summary: SUMMARY })
    const result = screen.getByTestId('proof-rush-result')
    expect(result.getAttribute('data-numbering-lag-max')).toBe('2')
    expect(result.getAttribute('data-violations')).toBe('0')
    expect(result.textContent).toContain('Failed webhooks, jobs and events3')
    expect((screen.getByTestId('proof-rush-start') as HTMLButtonElement).disabled).toBe(true)
    await waitFor(() => expect(calls.filter((call) => call.path === '/api/invariants').length).toBeGreaterThan(before))
  })
})
