// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { defaultPeriod } from '@/features/close/api'
import { ClosePeriodPage } from '@/features/close/ClosePeriodPage'
import { periodActions } from '@/features/close/close-model'
import { mockApi, renderPage } from '@/features/banking/testing'

const PERIOD = { id: 'p-nov', code: '2026-11', start: '2026-11-01', end: '2026-11-30', status: 'OPEN', version: 3, isLatestClosed: false, closeCount: 0 }

function task(taskKey: string, kind: string, extra: Record<string, unknown> = {}) {
  return { id: `t-${taskKey}`, taskKey, kind, nameEn: taskKey, nameAr: 'مهمة', ordinal: 1, required: true, severity: 'BLOCKING', dueOn: '2026-12-02', ownerRole: 'accountant', state: 'NOT_STARTED', version: 0, data: {}, ...extra }
}

const CHECKLIST = {
  period: PERIOD,
  tasks: [
    task('check.bank-reconciled', 'CHECK', {
      checkKey: 'bank-reconciled',
      state: 'BLOCKED',
      lastCheck: { status: 'FAIL', violations: 1, evidence: [{ kind: 'BANK_LINE', id: 'line-9', label: 'PCB-EGP line 9', amountMinor: 120000 }] },
    }),
    task('procedure.accruals', 'PROCEDURE', { procedure: 'ACCRUALS' }),
    task('manual.vat_return_locked', 'MANUAL'),
  ],
  readiness: { softClose: { ready: false, blockers: [{ taskKey: 'check.bank-reconciled' }] }, close: { ready: false, blockers: [] } },
  latePostings: { count: 2, amountMinor: 5000 },
}

const PREPARER = ['close:read', 'close:prepare', 'close:close']

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('close checklist', () => {
  it('renders checks with status, violations and evidence, and runs the checks', async () => {
    const calls = mockApi({
      'GET /api/periods/p-nov/checklist': () => CHECKLIST,
      'GET /api/periods': () => ({ items: [{ id: 'p-nov', code: '2026-11', kind: 'REGULAR', status: 'OPEN', startDate: '2026-11-01' }] }),
      'POST /api/periods/p-nov/procedures/CHECKS': () => ({ procedure: 'CHECKS', checks: [] }),
    })
    renderPage(<ClosePeriodPage />, { persona: 'finance_manager', path: '/app/close/p-nov', pattern: '/app/close/:periodId' })
    const chip = await screen.findByTestId('close-check-status-bank-reconciled')
    expect(chip.getAttribute('data-state')).toBe('FAIL')
    expect(screen.getByTestId('close-period-status').getAttribute('data-state')).toBe('OPEN')
    expect(screen.getByTestId('close-check-violations-bank-reconciled').textContent).toContain('1 violation')
    expect(screen.getByTestId('close-late-postings-link').textContent).toContain('2 late postings')
    fireEvent.click(screen.getByTestId('close-check-evidence-bank-reconciled'))
    expect(await screen.findByTestId('close-evidence-row-line-9')).toBeTruthy()
    fireEvent.click(screen.getByTestId('close-run-checks'))
    await waitFor(() => expect(calls.some((c) => c.path === '/api/periods/p-nov/procedures/CHECKS')).toBe(true))
    expect(calls.some((c) => c.path === '/api/periods/p-nov/checklist')).toBe(true)
  })

  it('offers the period transitions the status and permissions allow', () => {
    const all = (p: string) => PREPARER.includes(p) || p === 'periods:reopen'
    expect(periodActions('OPEN', false, all).map((a) => a.testId)).toEqual(['close-soft-close'])
    expect(periodActions('SOFT_CLOSED', false, all).map((a) => a.testId)).toEqual(['close-close'])
    expect(periodActions('REOPENED', false, all).map((a) => a.testId)).toEqual(['close-close'])
    expect(periodActions('CLOSED', true, all).map((a) => a.testId)).toEqual(['close-reopen'])
    expect(periodActions('CLOSED', false, all)).toEqual([])
    expect(periodActions('OPEN', false, () => false)).toEqual([])
  })

  it('opens the earliest regular period that is not closed', () => {
    const periods = [
      { id: 'o', kind: 'OPENING' as const, status: 'OPEN' as const, startDate: '2026-01-01' },
      { id: 'dec', kind: 'REGULAR' as const, status: 'OPEN' as const, startDate: '2026-12-01' },
      { id: 'nov', kind: 'REGULAR' as const, status: 'SOFT_CLOSED' as const, startDate: '2026-11-01' },
    ]
    expect(defaultPeriod(periods)?.id).toBe('nov')
    expect(defaultPeriod([{ id: 'nov', kind: 'REGULAR', status: 'CLOSED', startDate: '2026-11-01' }])?.id).toBe('nov')
  })

  it('shows the problem of a refused procedure', async () => {
    mockApi({
      'GET /api/periods/p-nov/checklist': () => CHECKLIST,
      'GET /api/periods': () => ({ items: [] }),
    })
    renderPage(<ClosePeriodPage />, { persona: 'finance_manager', path: '/app/close/p-nov', pattern: '/app/close/:periodId' })
    await waitFor(() => expect(screen.getByTestId('close-task-procedure.accruals')).toBeTruthy())
    expect(screen.getByTestId('close-task-state-procedure.accruals').getAttribute('data-state')).toBe('NOT_STARTED')
  })
})
