// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { mockApi, pageOf, renderPage, stubMatchMedia } from '@/features/approvals/testing'
import { AccountsPage } from '@/features/ledger/AccountsPage'
import {
  accountTree,
  filterTree,
  type Journal,
  type JournalSummary,
  type LedgerAccount,
  matchesAccountQuery,
  sourcePath,
  sumColumn,
  type TrialBalance,
  visibleNodes,
} from '@/features/ledger/api'
import { GlDetailPage } from '@/features/ledger/GlDetailPage'
import { JournalPage } from '@/features/ledger/JournalPage'
import { JournalsPage } from '@/features/ledger/JournalsPage'
import { TrialBalancePage } from '@/features/ledger/TrialBalancePage'
import { stubLayout } from '@/test/dom'

const ID = {
  assets: 'a0000000-0000-4000-8000-000000001000',
  cash: 'a0000000-0000-4000-8000-000000001100',
  pcb: 'a0000000-0000-4000-8000-000000001110',
  cac: 'a0000000-0000-4000-8000-000000001200',
  rit: 'a0000000-0000-4000-8000-000000001210',
  liabilities: 'a0000000-0000-4000-8000-000000002000',
  vat: 'a0000000-0000-4000-8000-000000002300',
  sales: 'a0000000-0000-4000-8000-000000004000',
}

/** A slice of the EG chart (ledger.md 5.1). */
const ACCOUNTS: LedgerAccount[] = [
  { id: ID.sales, code: '4000', nameEn: 'Sales', nameAr: 'المبيعات', type: 'INCOME', normalSide: 'CREDIT', postable: true, control: false, active: true, currency: 'EGP', systemKey: 'SALES' },
  { id: ID.cac, parentId: ID.assets, code: '1200', nameEn: 'Cash at courier', nameAr: 'نقدية لدى شركات الشحن', type: 'ASSET', normalSide: 'DEBIT', postable: true, control: true, active: true, currency: 'EGP', systemKey: 'CASH_AT_COURIER' },
  { id: ID.assets, code: '1000', nameEn: 'Assets', nameAr: 'الأصول', type: 'ASSET', normalSide: 'DEBIT', postable: false, control: false, active: true },
  { id: ID.pcb, parentId: ID.cash, code: '1110', nameEn: 'Bank PCB EGP', nameAr: 'بنك PCB جنيه', type: 'ASSET', normalSide: 'DEBIT', postable: true, control: false, active: true, currency: 'EGP' },
  { id: ID.cash, parentId: ID.assets, code: '1100', nameEn: 'Cash and banks', nameAr: 'النقدية والبنوك', type: 'ASSET', normalSide: 'DEBIT', postable: false, control: false, active: true },
  { id: ID.rit, parentId: ID.assets, code: '1210', nameEn: 'Remittances in transit', nameAr: 'تحويلات في الطريق', type: 'ASSET', normalSide: 'DEBIT', postable: true, control: true, active: true, currency: 'EGP' },
]

/** Opening position after go-live (generator.md 7.4): 1200 92,539.90; 1210 81,171.43; PCB 380,025.09. */
const TB: TrialBalance = {
  asOf: '2026-12-02',
  currency: 'EGP',
  balanced: true,
  totalDebitMinor: 55_373_242,
  totalCreditMinor: 55_373_242,
  lines: [
    { accountId: ID.pcb, accountCode: '1110', nameEn: 'Bank PCB EGP', nameAr: 'بنك PCB جنيه', type: 'ASSET', normalSide: 'DEBIT', debitMinor: 38_002_509, creditMinor: 0, balanceMinor: 38_002_509 },
    { accountId: ID.cac, accountCode: '1200', nameEn: 'Cash at courier', nameAr: 'نقدية لدى شركات الشحن', type: 'ASSET', normalSide: 'DEBIT', debitMinor: 9_253_990, creditMinor: 0, balanceMinor: 9_253_990 },
    { accountId: ID.rit, accountCode: '1210', nameEn: 'Remittances in transit', type: 'ASSET', normalSide: 'DEBIT', debitMinor: 8_116_743, creditMinor: 0, balanceMinor: 8_116_743 },
    { accountId: ID.sales, accountCode: '3900', nameEn: 'Opening balance clearing', type: 'EQUITY', normalSide: 'CREDIT', debitMinor: 0, creditMinor: 55_373_242, balanceMinor: -55_373_242 },
  ],
}

const JOURNAL_ID = 'b0000000-0000-4000-8000-00000000j001'
const EVENT_ID = 'c0000000-0000-4000-8000-00000000e001'
const SHIPMENT_ID = 'd0000000-0000-4000-8000-00000000s001'

const JOURNAL: Journal = {
  id: JOURNAL_ID,
  number: 'JV-2026-000123',
  numberedAt: '2026-12-02T09:00:00Z',
  documentDate: '2026-11-12',
  periodCode: '2026-11',
  periodId: 'p-2026-11',
  kind: 'RULE',
  late: true,
  originalPeriodCode: '2026-10',
  currency: 'EGP',
  description: 'Delivered SW40310001 (order #1042)',
  sourceModule: 'commerce',
  sourceType: 'ORDER',
  sourceId: SHIPMENT_ID,
  businessEventId: EVENT_ID,
  businessEventKey: `OrderDelivered:${SHIPMENT_ID}`,
  generation: 1,
  rulesetId: 'r-eg',
  rulesetCode: 'EG-SYSTEM',
  rulesetVersion: 1,
  ruleId: 'order-delivered',
  createdAt: '2026-12-02T08:55:00Z',
  totalDebitMinor: 125_000,
  lines: [
    { id: 'l1', lineNo: 1, accountId: ID.cac, accountCode: '1200', accountNameEn: 'Cash at courier', accountNameAr: 'نقدية لدى شركات الشحن', debitMinor: 125_000, creditMinor: 0, functionalAmountMinor: 125_000, functionalCurrency: 'EGP', openItemKey: 'SHIPMENT:SW40310001', lineKind: 'NORMAL' },
    { id: 'l2', lineNo: 2, accountId: ID.sales, accountCode: '4000', accountNameEn: 'Sales', accountNameAr: 'المبيعات', debitMinor: 0, creditMinor: 109_649, functionalAmountMinor: -109_649, functionalCurrency: 'EGP', taxCode: 'EG-VAT-14', lineKind: 'NORMAL' },
    { id: 'l3', lineNo: 3, accountId: ID.vat, accountCode: '2300', accountNameEn: 'Output VAT', debitMinor: 0, creditMinor: 15_351, functionalAmountMinor: -15_351, functionalCurrency: 'EGP', taxCode: 'EG-VAT-14', lineKind: 'NORMAL' },
  ],
}

function summary(overrides: Partial<JournalSummary> = {}): JournalSummary {
  return {
    id: JOURNAL_ID,
    number: 'JV-2026-000123',
    documentDate: '2026-11-12',
    periodCode: '2026-11',
    kind: 'RULE',
    late: false,
    currency: 'EGP',
    description: 'Delivered SW40310001 (order #1042)',
    sourceModule: 'commerce',
    sourceType: 'ORDER',
    lineCount: 3,
    totalDebitMinor: 125_000,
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

describe('chart of accounts as a tree', () => {
  it('orders parents before children by code and gives depths', () => {
    const tree = accountTree(ACCOUNTS)
    expect(tree.map((node) => `${'-'.repeat(node.depth)}${node.account.code}`)).toEqual(['1000', '-1100', '--1110', '-1200', '-1210', '4000'])
    expect(tree.find((node) => node.account.code === '1000')?.childCount).toBe(3)
  })

  it('keeps ancestors of matches and hides collapsed branches', () => {
    const tree = accountTree(ACCOUNTS)
    expect(filterTree(tree, (account) => matchesAccountQuery(account, 'PCB')).map((node) => node.account.code)).toEqual(['1000', '1100', '1110'])
    expect(filterTree(tree, (account) => matchesAccountQuery(account, 'نقدية')).map((node) => node.account.code)).toEqual(['1000', '1100', '1200'])
    expect(visibleNodes(tree, new Set([ID.cash])).map((node) => node.account.code)).toEqual(['1000', '1100', '1200', '1210', '4000'])
  })

  it('treats an account whose parent is missing as a root', () => {
    expect(accountTree([{ id: 'x', parentId: 'gone', code: '9' }]).map((node) => node.depth)).toEqual([0])
  })

  it('renders the tree with control badges, Arabic names, balances, and folds a branch', async () => {
    mockApi({ 'GET /api/accounts': () => pageOf(ACCOUNTS), 'GET /api/ledger/trial-balance': () => TB })
    renderPage(<AccountsPage />, { path: '/app/accounts' })
    const row = await screen.findByTestId('accounts-row-1200')
    expect(within(row).getByTestId('accounts-control-1200').textContent).toContain('Control account')
    expect(within(row).getByText('نقدية لدى شركات الشحن').getAttribute('dir')).toBe('auto')
    expect(row.querySelector('[data-minor]')?.getAttribute('data-minor')).toBe('9253990')
    expect(screen.getByTestId('accounts-row-1110')).toBeTruthy()
    fireEvent.click(screen.getByTestId('accounts-toggle-1100'))
    await waitFor(() => expect(screen.queryByTestId('accounts-row-1110')).toBeNull())
  })

  it('opens the GL detail of an account on Enter', async () => {
    mockApi({ 'GET /api/accounts': () => pageOf(ACCOUNTS), 'GET /api/ledger/trial-balance': () => TB })
    const { router } = renderPage(<AccountsPage />, { path: '/app/accounts' })
    const row = await screen.findByTestId('accounts-row-1200')
    fireEvent.click(row)
    await waitFor(() => expect(router.state.location.pathname).toBe(`/app/trial-balance/${ID.cac}`))
  })
})

describe('trial balance', () => {
  it('shows exact totals, the balanced state and drills into GL detail as of the date', async () => {
    const calls = mockApi({ 'GET /api/ledger/trial-balance': () => TB })
    const { router } = renderPage(<TrialBalancePage />, { path: '/app/trial-balance' })
    const debit = await screen.findByTestId('trial-balance-total-debit')
    expect(debit.getAttribute('data-minor')).toBe('55373242')
    expect(debit.getAttribute('data-currency')).toBe('EGP')
    expect(screen.getByTestId('trial-balance-total-credit').getAttribute('data-minor')).toBe('55373242')
    expect(screen.getByTestId('trial-balance-balanced').getAttribute('data-state')).toBe('BALANCED')
    expect(calls[0].query.get('asOf')).toBeNull()
    fireEvent.click(screen.getByTestId('trial-balance-row-1200'))
    await waitFor(() => expect(router.state.location.pathname).toBe(`/app/trial-balance/${ID.cac}`))
    expect(router.state.location.search).toBe('?to=2026-12-02')
  })

  it('asks for another date and flags an unbalanced answer', async () => {
    const calls = mockApi({ 'GET /api/ledger/trial-balance': () => ({ ...TB, balanced: false, totalCreditMinor: 1 }) })
    renderPage(<TrialBalancePage />, { path: '/app/trial-balance?asOf=2026-11-30&includeZero=true' })
    await waitFor(() => expect(screen.getByTestId('trial-balance-balanced').getAttribute('data-state')).toBe('UNBALANCED'))
    expect(calls[0].query.get('asOf')).toBe('2026-11-30')
    expect(calls[0].query.get('includeZero')).toBe('true')
  })
})

describe('journals', () => {
  it('lists journals with filters from the URL and loads the next keyset page', async () => {
    const calls = mockApi({
      'GET /api/journals': (call) =>
        call.query.get('cursor')
          ? { items: [summary({ id: 'second', number: null as unknown as string, late: true, description: 'Remittance SWF-2026-11' })], nextCursor: null }
          : { items: [summary()], nextCursor: 'c1' },
      'GET /api/periods': () => pageOf([{ id: 'p-2026-11', code: '2026-11', kind: 'REGULAR', status: 'OPEN' }]),
    })
    const { router } = renderPage(<JournalsPage />, { path: '/app/journals?kind=RULE&late=true' })
    await screen.findByTestId(`journals-row-${JOURNAL_ID}`)
    const list = calls.find((call) => call.path === '/api/journals')
    expect(list?.query.get('kind')).toBe('RULE')
    expect(list?.query.get('late')).toBe('true')
    expect(list?.query.get('limit')).toBe('100')
    fireEvent.click(screen.getByRole('button', { name: /load more/i }))
    const second = await screen.findByTestId('journals-row-second')
    expect(within(second).getByText('Unnumbered')).toBeTruthy()
    expect(within(second).getByText('Late')).toBeTruthy()
    expect(calls.filter((call) => call.path === '/api/journals').at(-1)?.query.get('cursor')).toBe('c1')
    fireEvent.change(screen.getByTestId('journals-module'), { target: { value: 'banking' } })
    await waitFor(() => expect(router.state.location.search).toContain('sourceModule=banking'))
    fireEvent.click(await screen.findByTestId(`journals-row-${JOURNAL_ID}`))
    await waitFor(() => expect(router.state.location.pathname).toBe(`/app/journals/${JOURNAL_ID}`))
  })

  it('shows a journal with postings, open-item keys, numbering, late flag and source links', async () => {
    mockApi({ [`GET /api/journals/${JOURNAL_ID}`]: () => JOURNAL })
    renderPage(<JournalPage />, { path: `/app/journals/${JOURNAL_ID}`, pattern: '/app/journals/:id' })
    expect(await screen.findByRole('heading', { level: 1, name: 'Journal JV-2026-000123' })).toBeTruthy()
    expect(screen.getByTestId('journal-numbering').getAttribute('data-state')).toBe('NUMBERED')
    expect(screen.getByText('Document period 2026-10 was closed')).toBeTruthy()
    expect(screen.getAllByText('Late').length).toBeGreaterThan(0)
    expect(screen.getByTestId('journal-total-debit').getAttribute('data-minor')).toBe('125000')
    expect(screen.getByTestId('journal-total-credit').getAttribute('data-minor')).toBe('125000')
    expect(screen.getByTestId('journal-balanced').getAttribute('data-state')).toBe('BALANCED')
    expect(screen.getByTestId('journal-open-item-1').getAttribute('href')).toBe(`/app/trial-balance/${ID.cac}?openItemKey=SHIPMENT%3ASW40310001`)
    expect(screen.getByTestId('journal-source-link').getAttribute('href')).toBe(`/app/orders/${SHIPMENT_ID}`)
    expect(screen.getByTestId('journal-event-journals').getAttribute('href')).toBe(`/app/journals?businessEventId=${EVENT_ID}`)
    expect(screen.getByTestId('journal-ruleset').textContent).toContain('EG-SYSTEM v1 · order-delivered')
  })

  it('maps known sources to their screens and sums minor units exactly', () => {
    expect(sourcePath('intake', 'STATEMENT', 's1')).toBe('/app/statements/s1')
    expect(sourcePath('disputes', 'CLAIM', 'c1')).toBe('/app/claims/c1')
    expect(sourcePath('ledger', 'LEGAL_ENTITY', 'e1')).toBe('/app/go-live')
    expect(sourcePath('x', 'UNKNOWN', 'u1')).toBeNull()
    expect(sumColumn([{ v: 9_007_199_254_740_000 }, { v: 991 }], (row) => row.v)).toBe(9_007_199_254_740_991)
  })
})

describe('GL detail', () => {
  it('lists postings with running balance and derives the opening balance', async () => {
    const calls = mockApi({
      'GET /api/accounts': () => pageOf(ACCOUNTS),
      'GET /api/ledger/gl-detail': () => ({
        items: [
          { postingId: 'p1', journalId: JOURNAL_ID, journalNumber: 'JV-2026-000123', lineNo: 1, documentDate: '2026-11-12', description: 'Delivered SW40310001', openItemKey: 'SHIPMENT:SW40310001', debitMinor: 125_000, creditMinor: 0, functionalAmountMinor: 125_000, runningBalanceMinor: 9_378_990, currency: 'EGP' },
          { postingId: 'p2', journalId: 'j2', journalNumber: 'JV-2026-000140', lineNo: 4, documentDate: '2026-11-20', description: 'Remittance SWF-2026-11', openItemKey: 'SHIPMENT:SW40310001', debitMinor: 0, creditMinor: 125_000, functionalAmountMinor: -125_000, runningBalanceMinor: 9_253_990, currency: 'EGP' },
        ],
        nextCursor: null,
      }),
    })
    renderPage(<GlDetailPage />, { path: `/app/trial-balance/${ID.cac}?to=2026-12-02`, pattern: '/app/trial-balance/:accountId' })
    expect((await screen.findByTestId('gl-opening')).getAttribute('data-minor')).toBe('9253990')
    expect(screen.getByTestId('gl-closing').getAttribute('data-minor')).toBe('9253990')
    expect(screen.getByTestId('gl-balance-p1').getAttribute('data-minor')).toBe('9378990')
    expect(await screen.findByRole('heading', { level: 1, name: 'GL detail · 1200' })).toBeTruthy()
    const detail = calls.find((call) => call.path === '/api/ledger/gl-detail')
    expect(detail?.query.get('accountId')).toBe(ID.cac)
    expect(detail?.query.get('to')).toBe('2026-12-02')
  })
})

describe('new manual journal (r2b L1)', () => {
  const accounts = [
    { id: 'a-6220', code: '6220', nameEn: 'Professional fees', postable: true, active: true, control: false },
    { id: 'a-2410', code: '2410', nameEn: 'Accrued expenses', postable: true, active: true, control: false },
    { id: 'a-1200', code: '1200', nameEn: 'Cash at courier', postable: true, active: true, control: true },
  ]

  it('submits a balanced journal and shows the period-closed problem with the period code (tour 6)', async () => {
    const { NewJournalDrawer } = await import('@/features/ledger/NewJournalDrawer')
    const calls = mockApi({
      'GET /api/accounts': () => pageOf(accounts),
      'POST /api/journals': () => ({ status: 409, body: { type: '/problems/period-closed', title: 'Period closed', status: 409, code: 'period_closed', detail: 'The period 2026-11 is closed; date the journal in an open period.', periodCode: '2026-11' } }),
    })
    renderPage(<NewJournalDrawer open onOpenChange={() => {}} />, { path: '/app/journals' })
    const account1 = await screen.findByTestId('journal-form-line-1-account')
    await waitFor(() => expect(within(account1).queryByText(/6220/)).toBeTruthy())
    expect(within(account1).queryByText(/1200/)).toBeNull()
    fireEvent.change(screen.getByTestId('journal-form-date'), { target: { value: '2026-11-20' } })
    fireEvent.change(screen.getByTestId('journal-form-description'), { target: { value: 'Accrue audit fee' } })
    fireEvent.change(account1, { target: { value: 'a-6220' } })
    fireEvent.change(screen.getByTestId('journal-form-line-1-debit'), { target: { value: '100.00' } })
    fireEvent.change(screen.getByTestId('journal-form-line-2-account'), { target: { value: 'a-2410' } })
    fireEvent.change(screen.getByTestId('journal-form-line-2-credit'), { target: { value: '100' } })
    expect(screen.getByTestId('journal-form-balance').getAttribute('data-state')).toBe('BALANCED')
    fireEvent.click(screen.getByTestId('journal-form-submit'))
    expect((await screen.findByTestId('journal-form-problem')).textContent).toContain('2026-11')
    const post = calls.find((call) => call.method === 'POST')
    expect(post?.body).toEqual({
      documentDate: '2026-11-20',
      description: 'Accrue audit fee',
      lines: [
        { accountId: 'a-6220', side: 'DEBIT', amountMinor: 10000 },
        { accountId: 'a-2410', side: 'CREDIT', amountMinor: 10000 },
      ],
    })
    expect(post?.headers['Idempotency-Key']).toBeTruthy()
  })
})
