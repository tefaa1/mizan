// @vitest-environment jsdom
import { cleanup, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { gaugeValue, invariantGauges, type ProofJson, q, readProofJson } from '@/features/proof/proof-model'
import { ProofPage } from '@/features/proof/ProofPage'
import { mockApi, renderPage, stubMatchMedia } from '@/features/reports/testing'
import placeholderFile from '../../../public/proof/proof.json?raw'

/** A proof.json as scripts/lib/proof-artifacts.mjs writes it after a full build (one artifact missing). */
const BUILT: ProofJson = {
  stamp: { generated: true, commit: '3f9a1c2', dirty: true, date: '2026-12-14T20:00:00Z', os: 'Windows 11', cpus: 20, memoryGb: 31.4, java: '25.0.4', node: '24.11.0' },
  invariants: {
    source: 'seed tenant, after the build (artifact invariants-seed.json)',
    checks: [
      { id: 'journals_balance', label: 'Every journal balances', violations: 0 },
      { id: 'open_items_tie_to_control', label: 'Open items tie to their control accounts', violations: 0 },
    ],
  },
  rls: {
    source: 'rls-coverage.json',
    readable: { table: 48, partition: 24, view: 61, matview: 0, foreign: 0 },
    covered: 126,
    exceptions: [{ relation: 'public.job', reason: 'cross-tenant queue' }],
    uncovered: [],
  },
  tests: {
    backendUnit: { passed: 412, total: 412, failed: 0, skipped: 0, source: 'backend/target/surefire-reports (88 files)' },
    backendIntegration: { passed: 1180, total: 1182, failed: 2, skipped: 0, source: 'backend/target/failsafe-reports (140 files)' },
    webUnit: { passed: 318, total: 318, failed: 0, skipped: 0, source: 'web/target/vitest-report.json' },
    tours: { passed: null, total: null, failed: null, skipped: null, flaky: null, source: 'e2e/artifacts/playwright-report.json', missing: 'e2e/artifacts/playwright-report.json not found' },
  },
  spikes: [
    { id: 'a', name: 'Set-based posting', target: '>= 5,000 postings/s', measured: 18250, unit: 'postings/s', pass: true, artifact: 'spike-a-posting.json' },
    { id: 'b', name: 'Seed build and clone', target: 'clone <= 10 s', measured: 3.4, unit: 's', pass: true, artifact: 'spike-b-clone.json' },
    { id: 'c', name: 'Hard layout through its mapped template', target: 'parses and passes the oracle', measured: true, unit: null, pass: true, artifact: 'spike-c-hard-layout.json' },
    { id: 'd', name: 'Subset-sum at the candidate cap', target: '<= 200 ms and agrees with brute force', measured: null, unit: 'ms', pass: null, artifact: 'spike-d-subset-sum.json', missing: 'no spike-d*.json in backend/target/artifacts' },
  ],
}

let restoreMedia: () => void
beforeAll(() => {
  restoreMedia = stubMatchMedia()
})
afterAll(() => restoreMedia())
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('proof model', () => {
  it('reads anything without a stamp as no artifacts', () => {
    expect(readProofJson(null).stamp.generated).toBe(false)
    expect(readProofJson({ stamp: { generated: 'yes' } }).stamp.generated).toBe(false)
  })

  it('merges seed and live checks into one gauge per id, live first', () => {
    const gauges = invariantGauges(BUILT.invariants, [
      { check: 'journals_balance', description: 'Every journal balances', violations: 0 },
      { check: 'statement_lines_settled', description: 'Every posted statement line settled', violations: 2 },
    ])
    expect(gauges.map((gauge) => [gauge.id, gauge.seed, gauge.live])).toEqual([
      ['journals_balance', 0, 0],
      ['open_items_tie_to_control', 0, undefined],
      ['statement_lines_settled', null, 2],
    ])
    expect(gauges.map(gaugeValue)).toEqual([0, 0, 2])
    expect(q('journals_balance')).toBe('journals-balance')
  })

  // public/proof/proof.json is the placeholder (generated false) in a fresh checkout and the stamped artifact set once
  // scripts/proof-artifacts.sh has run before the web build (the R1 gate's order); both must be well formed.
  it('ships a proof.json that is the placeholder or a stamped artifact set', () => {
    const shipped = JSON.parse(placeholderFile) as ProofJson
    expect(typeof shipped.stamp.generated).toBe('boolean')
    if (shipped.stamp.generated) {
      expect(shipped.stamp.date).toMatch(/^\d{4}-\d{2}-\d{2}T/)
      expect(shipped.invariants).toBeDefined()
      expect(shipped.rls).toBeDefined()
      expect(shipped.tests).toBeDefined()
    }
  })
})

describe('proof page', () => {
  it('shows "No artifacts yet" and no numbers for the placeholder', async () => {
    mockApi({
      'GET /proof/proof.json': () => ({ stamp: { generated: false } }),
      'GET /api/invariants': () => ({ status: 401, body: { title: 'Unauthorized', status: 401, code: 'unauthenticated' } }),
    })
    renderPage(<ProofPage />, { path: '/proof' })
    expect(await screen.findByTestId('proof-no-artifacts')).toBeTruthy()
    expect(screen.getByText('No artifacts yet')).toBeTruthy()
    expect(screen.getByTestId('proof-page').querySelector('[data-violations],[data-uncovered],[data-passed]')).toBeNull()
    expect(screen.getByTestId('proof-page').textContent?.replace('day-1', '')).not.toMatch(/\d/)
  })

  it('renders every section from proof.json with its artifact, and the live sandbox invariants', async () => {
    const calls = mockApi({
      'GET /proof/proof.json': () => BUILT,
      'GET /api/invariants': () => [
        { check: 'journals_balance', description: 'Every journal balances', violations: 0 },
        { check: 'open_items_tie_to_control', description: 'Open items tie', violations: 0 },
      ],
    })
    renderPage(<ProofPage />, { path: '/proof' })

    const gauge = await screen.findByTestId('proof-invariant-journals-balance')
    expect(gauge.getAttribute('data-violations')).toBe('0')
    await waitFor(() => expect(gauge.getAttribute('data-live-violations')).toBe('0'))
    expect(within(gauge).getByText('Your sandbox, live')).toBeTruthy()
    expect(screen.getByText('From seed tenant, after the build (artifact invariants-seed.json)')).toBeTruthy()

    const rls = screen.getByTestId('proof-rls-coverage')
    expect(rls.getAttribute('data-uncovered')).toBe('0')
    expect(within(rls).getByText('Every readable relation is covered')).toBeTruthy()
    expect(within(rls).getByText('From rls-coverage.json')).toBeTruthy()

    const unit = screen.getByTestId('proof-tests-backendunit')
    expect(unit.textContent).toContain('412')
    expect(within(screen.getByTestId('proof-tests-backendintegration')).getByText('1180 / 1182 passed')).toBeTruthy()
    expect(within(screen.getByTestId('proof-tests-backendintegration')).getByText(/2 failed/)).toBeTruthy()
    const tours = screen.getByTestId('proof-tests-tours')
    expect(within(tours).getByText('missing')).toBeTruthy()
    expect(within(tours).getByText('(e2e/artifacts/playwright-report.json not found)')).toBeTruthy()
    expect(tours.hasAttribute('data-passed')).toBe(false)

    expect(screen.getByTestId('proof-spike-a').getAttribute('data-pass')).toBe('true')
    expect(within(screen.getByTestId('proof-spike-a')).getByText('18,250 postings/s')).toBeTruthy()
    expect(within(screen.getByTestId('proof-spike-c')).getByText('yes')).toBeTruthy()
    const missingSpike = screen.getByTestId('proof-spike-d')
    expect(within(missingSpike).getByText('(no spike-d*.json in backend/target/artifacts)')).toBeTruthy()
    expect(within(missingSpike).getByText('From spike-d-subset-sum.json')).toBeTruthy()
    expect(within(screen.getByTestId('proof-stamp')).getByText('3f9a1c2')).toBeTruthy()

    const live = calls.find((call) => call.path === '/api/invariants')
    expect(live?.method).toBe('GET')
    expect(document.querySelector('[data-ai-control]')).toBeNull()
  })

  it('says to sign in when the live check answers 401, and keeps the artifact gauges', async () => {
    mockApi({
      'GET /proof/proof.json': () => BUILT,
      'GET /api/invariants': () => ({ status: 401, body: { title: 'Unauthorized', status: 401, code: 'unauthenticated' } }),
    })
    renderPage(<ProofPage />, { path: '/proof' })
    expect(await screen.findByText('Sign in to the demo to check your own sandbox live.')).toBeTruthy()
    expect(screen.getByTestId('proof-invariant-open-items-tie-to-control').getAttribute('data-violations')).toBe('0')
  })
})
