// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import type { ApprovalRequest } from '@/features/approvals/api'
import { mockApi, renderPage, SEED_ENTITY_ID, SEED_USERS, stubMatchMedia } from '@/features/approvals/testing'
import { checkKey, type GoLive, type TieOutCheck, testIdKey } from '@/features/golive/api'
import { GoLivePage } from '@/features/golive/GoLivePage'
import { stubLayout } from '@/test/dom'

const REQUEST_ID = '7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d001'
const OPENING_JOURNAL_ID = '9f1e2d3c-0000-4000-8000-0000000000j1'

/** Go-live of the story (generator.md 7.4): 1200 92,539.90; 1210 81,171.43; PCB 380,025.09; DTB 134,402.35; 2100 0.00. */
function checks(passed = true): TieOutCheck[] {
  const control = (code: string, minor: number): TieOutCheck => ({
    checkId: `CONTROL_ACCOUNT_ITEMS:${code}`,
    kind: 'CONTROL_ACCOUNT_ITEMS',
    blocking: true,
    passed: true,
    accountCode: code,
    expectedMinor: minor,
    actualMinor: minor,
    differenceMinor: 0,
    currency: 'EGP',
  })
  const money = (code: string, account: string, minor: number, ok: boolean): TieOutCheck => ({
    checkId: `MONEY_ACCOUNT_BALANCE:${code}`,
    kind: 'MONEY_ACCOUNT_BALANCE',
    blocking: true,
    passed: ok,
    accountCode: account,
    moneyAccountCode: code,
    expectedMinor: minor,
    actualMinor: ok ? minor : minor - 5_000,
    differenceMinor: ok ? 0 : 5_000,
    currency: 'EGP',
    message: ok ? undefined : 'Bank balance 134,352.35 differs from the TB',
  })
  return [
    { checkId: 'TRIAL_BALANCE_BALANCED', kind: 'TRIAL_BALANCE_BALANCED', blocking: true, passed: true, expectedMinor: 0, actualMinor: 0, differenceMinor: 0, currency: 'EGP' },
    control('1200', 9_253_990),
    control('1210', 8_117_143),
    control('2100', 0),
    money('PCB-EGP', '1110', 38_002_509, true),
    money('DTB-EGP', '1120', 13_440_235, passed),
    { checkId: 'ITEM_KEYS_VALID', kind: 'ITEM_KEYS_VALID', blocking: true, passed: true },
    { checkId: 'SHIPMENT_KNOWN', kind: 'SHIPMENT_KNOWN', blocking: false, passed: true },
  ]
}

function goLive(overrides: Partial<GoLive> = {}): GoLive {
  return {
    entityId: SEED_ENTITY_ID,
    entityCode: 'EG01',
    state: 'IMPORTED',
    cutOverDate: '2026-11-01',
    openingPeriod: { id: 'p-open', code: '2026-OPENING', kind: 'OPENING', fiscalYear: 2026, startDate: '2026-10-01', endDate: '2026-10-31', status: 'OPEN' },
    files: [
      { statementId: 's-tb', importFileId: 'f-tb', kind: 'OPENING_TB', fileName: 'opening-tb.csv', statementRef: 'OPENING-TB-2026-10-31', revision: 1, lineCount: 6, uploadedAt: '2026-12-02T08:05:00Z' },
      { statementId: 's-cod', importFileId: 'f-cod', kind: 'OPENING_ITEMS', fileName: 'opening-items-swift-pending-cod.csv', revision: 1, lineCount: 151, uploadedAt: '2026-12-02T08:06:00Z' },
    ],
    totals: { trialBalanceDebitMinor: 68_813_877, trialBalanceCreditMinor: 68_813_877, openItemCount: 154, openItemTotalMinor: 68_813_877, currency: 'EGP' },
    ...overrides,
  }
}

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

describe('go-live', () => {
  it('runs the tie-outs, shows every check green and submits without a dialog (tour step 2)', async () => {
    let current = goLive()
    const calls = mockApi({
      'GET /api/go-live': () => current,
      'GET /api/import-files/f-tb': () => ({ file: { id: 'f-tb', state: 'PUBLISHED' }, oracle: { method: 'GOLIVE_TIE_OUT', outcome: 'VERIFIED', badge: 'Debits equal credits' } }),
      'POST /api/go-live/tie-outs': () => {
        current = goLive({ state: 'TIED_OUT', tieOuts: { passed: true, ranAt: '2026-12-02T09:00:00Z', checks: checks() } })
        return { state: 'TIED_OUT', report: current.tieOuts }
      },
      'POST /api/go-live/submit': () => {
        current = { ...current, approval: { requestId: REQUEST_ID, state: 'PENDING', makerId: SEED_USERS.accountant.id, submittedAt: '2026-12-02T09:05:00Z' } }
        return { approvalRequestId: REQUEST_ID, approvalState: 'PENDING', state: 'TIED_OUT' }
      },
      'GET /api/approval-requests/7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d001': () => ({ id: REQUEST_ID, state: 'PENDING', makerId: SEED_USERS.accountant.id, decidableByMe: false, version: 1 }),
    })
    renderPage(<GoLivePage />, { persona: 'accountant', path: '/app/go-live' })

    const state = await screen.findByTestId('golive-state')
    expect(state.getAttribute('data-state')).toBe('IMPORTED')
    expect(screen.getByTestId('golive-total-debit').getAttribute('data-minor')).toBe('68813877')
    expect((screen.getByTestId('golive-submit') as HTMLButtonElement).disabled).toBe(true)
    await waitFor(() => expect(screen.getByTestId('golive-file-check-f-tb').getAttribute('data-tone')).toBe('positive'))

    fireEvent.click(screen.getByTestId('golive-run-tieouts'))
    await waitFor(() => expect(screen.getByTestId('golive-state').getAttribute('data-state')).toBe('TIED_OUT'))
    for (const [index, check] of checks().entries()) {
      const chip = await screen.findByTestId(`golive-tieout-${testIdKey(checkKey(check, index))}`)
      expect(chip.getAttribute('data-tone')).toBe('positive')
    }
    expect(screen.getByTestId('golive-tieout-control-account-items-1200')).toBeTruthy()
    expect(screen.getByTestId('golive-tieout-money-account-balance-pcb-egp')).toBeTruthy()

    const submit = screen.getByTestId('golive-submit') as HTMLButtonElement
    await waitFor(() => expect(submit.disabled).toBe(false))
    fireEvent.click(submit)
    await waitFor(() => expect(calls.some((call) => call.method === 'POST' && call.path === '/api/go-live/submit')).toBe(true))
    expect(calls.find((call) => call.path === '/api/go-live/submit')?.body).toEqual({})
    expect(await screen.findByTestId('golive-approval-pending')).toBeTruthy()
    expect(screen.queryByTestId('golive-submit')).toBeNull()
  })

  it('marks a failed blocking check red, keeps Submit disabled and says why', async () => {
    mockApi({ 'GET /api/go-live': () => goLive({ state: 'IMPORTED', tieOuts: { passed: false, ranAt: '2026-12-02T09:00:00Z', checks: checks(false) } }) })
    renderPage(<GoLivePage />, { persona: 'accountant', path: '/app/go-live' })
    const failed = await screen.findByTestId('golive-tieout-money-account-balance-dtb-egp')
    expect(failed.getAttribute('data-tone')).toBe('negative')
    expect(failed.getAttribute('data-state')).toBe('FAILED')
    expect(screen.getByTestId('golive-tieouts-result').textContent).toContain('1 blocking check fails')
    expect((screen.getByTestId('golive-submit') as HTMLButtonElement).disabled).toBe(true)
    expect(screen.getByText('Run the tie-outs first.')).toBeTruthy()
  })

  it('lets the finance manager approve the pending go-live here as well', async () => {
    const request: ApprovalRequest = {
      id: REQUEST_ID,
      subjectType: 'GO_LIVE',
      subjectId: SEED_ENTITY_ID,
      makerId: SEED_USERS.accountant.id,
      makerName: 'Nadia Helmy',
      state: 'PENDING',
      requiredLevels: 1,
      currentLevel: 0,
      version: 4,
      decidableByMe: true,
      nextLevel: { level: 1, permission: 'golive:approve' },
    }
    const calls = mockApi({
      'GET /api/go-live': () =>
        goLive({
          state: 'TIED_OUT',
          tieOuts: { passed: true, checks: checks() },
          approval: { requestId: REQUEST_ID, state: 'PENDING', makerId: SEED_USERS.accountant.id, submittedAt: '2026-12-02T09:05:00Z' },
        }),
      'GET /api/approval-requests/7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d001': () => ({ body: request, etag: '"4"' }),
      'POST /api/approval-requests/7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d001/decisions': () => ({ ...request, state: 'APPROVED', version: 5 }),
    })
    renderPage(<GoLivePage />, { persona: 'finance_manager', path: '/app/go-live' })
    expect(screen.queryByTestId('golive-run-tieouts')).toBeNull()
    fireEvent.click(await screen.findByTestId('golive-approve'))
    await waitFor(() => expect(calls.some((call) => call.method === 'POST')).toBe(true))
    const post = calls.find((call) => call.method === 'POST')
    expect(post?.headers['If-Match']).toBe('"4"')
    expect(post?.body).toEqual({ decision: 'APPROVE' })
  })

  it('links the opening journal once POSTED', async () => {
    mockApi({ 'GET /api/go-live': () => goLive({ state: 'POSTED', openingJournalId: OPENING_JOURNAL_ID, approval: { requestId: REQUEST_ID, state: 'APPROVED' } }) })
    renderPage(<GoLivePage />, { persona: 'auditor', path: '/app/go-live' })
    expect((await screen.findByTestId('golive-state')).getAttribute('data-state')).toBe('POSTED')
    expect(screen.getByTestId('golive-opening-journal').getAttribute('href')).toBe(`/app/journals/${OPENING_JOURNAL_ID}`)
    const stepper = screen.getByTestId('golive-stepper')
    expect(within(stepper).getByText('Posted').closest('li')?.getAttribute('aria-current')).toBe('step')
  })
})

describe('testIdKey', () => {
  it('matches the tour\'s q() helper', () => {
    expect(testIdKey('CONTROL_ACCOUNT_ITEMS:1200')).toBe('control-account-items-1200')
    expect(testIdKey('--REMIT:SWIFT:SWF-2026-09--')).toBe('remit-swift-swf-2026-09')
  })
})

describe('go-live in Books mode (r2b 12, row 36)', () => {
  it('shows the full-trial-balance callout for a BOOKS entity only', async () => {
    mockApi({ 'GET /api/go-live': () => goLive(), 'GET /api/entities/current': () => ({ id: SEED_ENTITY_ID, code: 'EG01', mode: 'BOOKS' }) })
    renderPage(<GoLivePage />, { persona: 'accountant', path: '/app/go-live' })
    expect((await screen.findByTestId('golive-books-full-tb')).textContent).toContain('Opening balance clearing (3900)')
  })

  it('hides it in Finance-ops mode', async () => {
    mockApi({ 'GET /api/go-live': () => goLive(), 'GET /api/entities/current': () => ({ id: SEED_ENTITY_ID, code: 'EG01', mode: 'FINANCE_OPS' }) })
    renderPage(<GoLivePage />, { persona: 'accountant', path: '/app/go-live' })
    await screen.findByTestId('golive-state')
    await waitFor(() => expect(screen.queryByTestId('golive-books-full-tb')).toBeNull())
  })
})
