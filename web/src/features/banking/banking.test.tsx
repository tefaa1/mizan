// @vitest-environment jsdom
import { act, cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { stubLayout } from '@/test/dom'
import {
  AMBIGUOUS_GROUP,
  APPROVAL_MANUAL,
  DTB,
  GROUP_AMBIGUOUS,
  GROUP_MANUAL,
  GROUP_SUBSET,
  JOURNAL_ID,
  LEFTOVER_CANDIDATES,
  LINE_LEFTOVER,
  LINE_SUBSET,
  LINES,
  manualGroup,
  PCB,
  PCB_ID,
  SUBSET_GROUP,
} from './fixtures'
import { MoneyAccountsPage } from './MoneyAccountsPage'
import { ReconciliationPage } from './ReconciliationPage'
import { cursorOf, FakeEventSource, mockApi, pageOf, renderPage, SEED_USERS, stubMatchMedia } from './testing'
import { WorkbenchPage } from './WorkbenchPage'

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
beforeEach(() => FakeEventSource.install())
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

function workbenchRoutes(extra: Record<string, (call: never) => unknown> = {}) {
  return {
    'GET /api/money-accounts': () => pageOf([PCB, DTB]),
    'GET /api/bank-lines': (call: { query: URLSearchParams }) => {
      const states = call.query.getAll('state')
      return cursorOf(states.length > 0 ? LINES.filter((line) => states.includes(line.state ?? '')) : LINES)
    },
    [`GET /api/match-groups/${GROUP_SUBSET}`]: () => SUBSET_GROUP,
    [`GET /api/match-groups/${GROUP_AMBIGUOUS}`]: () => AMBIGUOUS_GROUP,
    [`GET /api/bank-lines/${LINE_LEFTOVER}/candidates`]: () => LEFTOVER_CANDIDATES,
    ...extra,
  }
}

describe('matching workbench', () => {
  it('draws connector lines from a subset-sum credit to its three remittances and flags the ambiguous case', async () => {
    mockApi(workbenchRoutes())
    renderPage(<WorkbenchPage />, { persona: 'analyst', path: '/app/workbench' })

    expect(await screen.findByTestId(`workbench-ambiguous-${GROUP_AMBIGUOUS}`)).toBeTruthy()
    const line = await screen.findByTestId(`workbench-line-${LINE_SUBSET}`)
    expect(within(line).getByText('حوالة واردة - نايل إكسبريس للشحن').getAttribute('dir')).toBe('auto')
    expect(line.querySelector('[data-state="MATCHED"]')).toBeTruthy()
    expect(line.querySelector('[data-minor="3610976"]')?.getAttribute('data-currency')).toBe('EGP')

    fireEvent.click(line)
    await screen.findByTestId('workbench-allocation-remit-nile-ne-20261111')
    await waitFor(() => expect(screen.getByTestId('connector-svg').querySelectorAll('g[data-connection]')).toHaveLength(3))
    expect(screen.getByTestId('workbench-group-state').getAttribute('data-state')).toBe('APPROVED')
  })

  it('lets the analyst propose a manual match and disables their own Approve button', async () => {
    let proposed = false
    const calls = mockApi(
      workbenchRoutes({
        'POST /api/match-groups': () => {
          proposed = true
          return { status: 201, body: manualGroup(), etag: '"1"' }
        },
        [`GET /api/match-groups/${GROUP_MANUAL}`]: () => manualGroup(),
      }),
    )
    renderPage(<WorkbenchPage />, { persona: 'analyst', path: '/app/workbench' })

    fireEvent.click(await screen.findByTestId(`workbench-line-${LINE_LEFTOVER}`))
    const candidate = await screen.findByTestId('workbench-candidate-remit-nile-ne-20261101')
    expect((screen.getByTestId('workbench-propose') as HTMLButtonElement).disabled).toBe(true)
    fireEvent.click(candidate)
    expect(candidate.getAttribute('aria-checked')).toBe('true')
    expect(screen.getByTestId('workbench-difference').getAttribute('data-minor')).toBe('0')

    fireEvent.click(screen.getByTestId('workbench-propose'))
    await waitFor(() => expect(proposed).toBe(true))
    const post = calls.find((call) => call.method === 'POST' && call.path === '/api/match-groups')
    expect(post?.body).toEqual({
      bankLineIds: [LINE_LEFTOVER],
      allocations: [{ accountKey: 'REMITTANCE_IN_TRANSIT', openItemKey: 'REMIT:NILE:NE-20261101', amountMinor: 532_524 }],
    })

    const approve = (await screen.findByTestId('workbench-approve')) as HTMLButtonElement
    expect(approve.disabled).toBe(true)
    expect(screen.getByTestId('workbench-approve-reason').textContent).toMatch(/segregation of duties/)
    expect(approve.getAttribute('aria-describedby')).toBe(screen.getByTestId('workbench-approve-reason').id)
    expect(document.querySelector('[data-ai-control]')).toBeNull()
  })

  it('lets the finance manager claim the next proposal and approve it with the keyboard', async () => {
    let approved = false
    const claimed = manualGroup({ claimedBy: SEED_USERS.finance_manager.id, claimExpiresAt: '2999-01-01T00:00:00Z', version: 2 })
    const calls = mockApi(
      workbenchRoutes({
        'POST /api/match-groups/claim-next': () => claimed,
        [`GET /api/match-groups/${GROUP_MANUAL}`]: () =>
          approved ? manualGroup({ state: 'APPROVED', approvedBy: SEED_USERS.finance_manager.id, version: 3 }) : claimed,
        [`POST /api/approval-requests/${APPROVAL_MANUAL}/decisions`]: () => {
          approved = true
          return { id: APPROVAL_MANUAL, state: 'APPROVED', version: 2 }
        },
        'GET /api/business-events': (call: { query: URLSearchParams }) => {
          expect(call.query.get('sourceId')).toBe(GROUP_MANUAL)
          return cursorOf([{ id: 'e1', eventKey: `BankLineMatched:${GROUP_MANUAL}`, sourceId: GROUP_MANUAL, status: 'POSTED', journalId: JOURNAL_ID }])
        },
      }),
    )
    renderPage(<WorkbenchPage />, { persona: 'finance_manager', path: '/app/workbench' })

    fireEvent.click(await screen.findByTestId('workbench-claim-next'))
    await screen.findByTestId('workbench-group')
    await waitFor(() => expect((screen.getByTestId('workbench-approve') as HTMLButtonElement).disabled).toBe(false))

    await act(async () => {
      fireEvent.keyDown(document.body, { key: 'a' })
    })
    await waitFor(() => expect(approved).toBe(true))
    const decision = calls.find((call) => call.path.endsWith('/decisions'))
    expect(decision?.body).toEqual({ decision: 'APPROVE' })
    expect(decision?.headers['If-Match']).toBe('"1"')
    expect(calls.some((call) => call.path === `/api/match-groups/${GROUP_MANUAL}/claim`)).toBe(false)

    const journal = await screen.findByTestId('workbench-clearing-journal')
    expect(journal.getAttribute('href')).toBe(`/app/journals/${JOURNAL_ID}`)
  })

  it('rejects with a reason, entirely by keyboard', async () => {
    const claimed = manualGroup({ claimedBy: SEED_USERS.finance_manager.id, claimExpiresAt: '2999-01-01T00:00:00Z', version: 2 })
    const calls = mockApi(
      workbenchRoutes({
        'POST /api/match-groups/claim-next': () => claimed,
        [`GET /api/match-groups/${GROUP_MANUAL}`]: () => claimed,
        [`POST /api/approval-requests/${APPROVAL_MANUAL}/decisions`]: () => ({ id: APPROVAL_MANUAL, state: 'REJECTED', version: 2 }),
      }),
    )
    renderPage(<WorkbenchPage />, { persona: 'finance_manager', path: '/app/workbench' })
    await screen.findByTestId(`workbench-line-${LINE_SUBSET}`)
    await act(async () => {
      fireEvent.keyDown(document.body, { key: 'n' })
    })
    await screen.findByTestId('workbench-group')
    await act(async () => {
      fireEvent.keyDown(document.body, { key: 'r' })
    })
    const reason = await screen.findByTestId('workbench-reject-reason')
    fireEvent.change(reason, { target: { value: 'NE-20261101 was already banked at DTB' } })
    fireEvent.click(screen.getByTestId('workbench-reject-confirm'))
    await waitFor(() => expect(calls.some((call) => call.path.endsWith('/decisions'))).toBe(true))
    expect(calls.find((call) => call.path.endsWith('/decisions'))?.body).toEqual({ decision: 'REJECT', reason: 'NE-20261101 was already banked at DTB' })
  })

  it('shows auto-match progress from the matching topic', async () => {
    mockApi(workbenchRoutes())
    renderPage(<WorkbenchPage />, { persona: 'analyst', path: '/app/workbench' })
    await screen.findByTestId(`workbench-line-${LINE_SUBSET}`)
    expect(FakeEventSource.instances.some((source) => source.url === '/api/events?topics=matching')).toBe(true)
    act(() => FakeEventSource.emit('auto-match.progress', { moneyAccountId: PCB_ID, processed: 4, total: 10 }))
    expect((await screen.findByTestId('workbench-auto-match-progress')).textContent).toMatch(/4 of 10/)
  })
})

describe('money accounts and bank rules', () => {
  it('lists accounts with balances and activates a draft rule with If-Match', async () => {
    let activated = false
    const draft = {
      id: '6d000000-0000-4000-8000-000000000002',
      code: 'BANK-CHARGES',
      name: 'Bank charges',
      ruleVersion: 2,
      category: 'BANK_CHARGES',
      direction: 'OUT',
      narrationAny: ['عمولة تحويل', 'مصاريف إدارة حساب', 'account maintenance fee'],
      priority: 10,
      state: 'DRAFT',
      categorizedLines: 0,
      version: 1,
    }
    const calls = mockApi({
      'GET /api/money-accounts': () => pageOf([PCB, DTB]),
      'GET /api/bank-rules': () => pageOf([draft, { ...draft, id: '6d000000-0000-4000-8000-000000000001', ruleVersion: 1, state: activated ? 'SUPERSEDED' : 'ACTIVE', categorizedLines: 3 }]),
      [`POST /api/bank-rules/${draft.id}/activate`]: () => {
        activated = true
        return { ...draft, state: 'ACTIVE', version: 2 }
      },
    })
    renderPage(<MoneyAccountsPage />, { persona: 'finance_manager', path: '/app/money-accounts' })

    const balance = await screen.findByTestId('money-accounts-balance-pcb-egp')
    expect(balance.getAttribute('data-minor')).toBe('45142245')
    expect((await screen.findAllByText(/narration has “عمولة تحويل”/)).length).toBe(2)

    fireEvent.click(await screen.findByTestId(`bank-rules-activate-${draft.id}`))
    fireEvent.click(await screen.findByTestId('bank-rules-activate-confirm'))
    await waitFor(() => expect(activated).toBe(true))
    expect(calls.find((call) => call.path.endsWith('/activate'))?.headers['If-Match']).toBe('"1"')
  })

  it('hides rule management from roles without bankrules:manage', async () => {
    mockApi({ 'GET /api/money-accounts': () => pageOf([PCB]), 'GET /api/bank-rules': () => pageOf([]) })
    renderPage(<MoneyAccountsPage />, { persona: 'analyst', path: '/app/money-accounts' })
    await screen.findByTestId('money-accounts-balance-pcb-egp')
    expect(screen.queryByTestId('bank-rules-new')).toBeNull()
  })
})

describe('bank reconciliation statement', () => {
  it('shows bank vs book with outstanding items by type and the unexplained difference', async () => {
    const calls = mockApi({
      'GET /api/money-accounts': () => pageOf([PCB, DTB]),
      'GET /api/reconciliation-statement': () => ({
        moneyAccountId: PCB_ID,
        moneyAccountCode: 'PCB-EGP',
        currency: 'EGP',
        asOf: '2026-11-30',
        statementCoveredThrough: '2026-11-30',
        bankBalanceMinor: 45_142_245,
        bankNotInBook: [
          { bankLineId: LINE_LEFTOVER, amountMinor: 532_524, state: 'UNMATCHED', valueDate: '2026-11-30', narration: 'حواله وارده - نيل اكسبرس للشحن' },
          { bankLineId: 'l7', amountMinor: 2_830_938, state: 'PROPOSED', valueDate: '2026-11-24', narration: 'حوالة واردة - نايل إكسبريس للشحن' },
        ],
        bankNotInBookMinor: 3_363_462,
        bookNotInBank: [],
        bookNotInBankMinor: 0,
        bookBalanceMinor: 41_778_783,
        unexplainedDifferenceMinor: 0,
        reconciled: true,
        complete: true,
      }),
    })
    renderPage(<ReconciliationPage />, { persona: 'accountant', path: `/app/reconciliation?account=${PCB_ID}` })

    expect((await screen.findByTestId('reconciliation-unexplained')).getAttribute('data-minor')).toBe('0')
    expect(screen.getByTestId('reconciliation-state').getAttribute('data-state')).toBe('RECONCILED')
    expect(screen.getByTestId('reconciliation-bank-not-in-book').getAttribute('data-minor')).toBe('-3363462')
    expect(screen.getByTestId('reconciliation-bank-group-unmatched')).toBeTruthy()
    expect(screen.getByTestId('reconciliation-bank-group-proposed')).toBeTruthy()
    expect(calls.find((call) => call.path === '/api/reconciliation-statement')?.query.get('moneyAccountId')).toBe(PCB_ID)
  })
})
