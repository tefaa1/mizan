// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import type { ApprovalRequest } from '@/features/approvals/api'
import { ApprovalsPage } from '@/features/approvals/ApprovalsPage'
import { subjectLink } from '@/features/approvals/subjects'
import { mockApi, pageOf, renderPage, SEED_ENTITY_ID, SEED_USERS, stubMatchMedia } from '@/features/approvals/testing'
import { stubLayout } from '@/test/dom'

const GO_LIVE_ID = '7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d001'
const WRITE_OFF_ID = '7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d002'

/** The go-live the accountant submitted (seed, SPEC 6): EG01, opening TB 688,138.77 EGP, one level (golive:approve). */
function goLiveRequest(overrides: Partial<ApprovalRequest> = {}): ApprovalRequest {
  return {
    id: GO_LIVE_ID,
    entityId: SEED_ENTITY_ID,
    subjectType: 'GO_LIVE',
    subjectId: SEED_ENTITY_ID,
    makerId: SEED_USERS.accountant.id,
    makerName: 'Nadia Helmy',
    amount: { minor: 68_813_877, currency: 'EGP' },
    policyId: '00000000-0000-0000-0006-000000000003',
    policyVersion: 1,
    requiredLevels: 1,
    currentLevel: 0,
    state: 'PENDING',
    summary: 'Go-live of EG01 at cut-over 2026-11-01',
    payload: { cutOverDate: '2026-11-01' },
    createdAt: '2026-12-02T08:40:00Z',
    version: 1,
    nextLevel: { level: 1, permission: 'golive:approve' },
    decidableByMe: true,
    decisions: [],
    ...overrides,
  }
}

/** A write-off over 5,000 EGP: level 1 writeoffs:approve up to 5,000.00, level 2 approvals:final (the owner). */
function writeOffRequest(overrides: Partial<ApprovalRequest> = {}): ApprovalRequest {
  return {
    id: WRITE_OFF_ID,
    entityId: SEED_ENTITY_ID,
    subjectType: 'WRITE_OFF',
    subjectId: '5c1d2e3f-0000-4000-8000-00000000e001',
    makerId: SEED_USERS.analyst.id,
    makerName: 'Amir Saleh',
    amount: { minor: 1_199_000, currency: 'EGP' },
    policyId: '00000000-0000-0000-0006-000000000002',
    policyVersion: 1,
    requiredLevels: 2,
    currentLevel: 1,
    state: 'PENDING',
    summary: 'Write off SW40320058 (RTS-CONFIRMED)',
    payload: {},
    createdAt: '2026-12-02T09:10:00Z',
    version: 2,
    nextLevel: { level: 2, permission: 'approvals:final' },
    decidableByMe: false,
    decisions: [{ level: 1, decidedBy: SEED_USERS.finance_manager.id, decidedByName: 'Tarek Mansour', decision: 'APPROVE', decidedAt: '2026-12-02T09:30:00Z' }],
    ...overrides,
  }
}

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
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('approvals inbox', () => {
  it('lists the requests waiting for me and approves one click with If-Match', async () => {
    let decided = false
    const calls = mockApi({
      'GET /api/approval-requests': (call) => {
        expect(call.query.get('mine')).toBe('true')
        return pageOf(decided ? [] : [goLiveRequest()])
      },
      'POST /api/approval-requests/7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d001/decisions': () => {
        decided = true
        return { body: goLiveRequest({ state: 'APPROVED', currentLevel: 1, version: 2, decidableByMe: false }), etag: '"2"' }
      },
    })
    renderPage(<ApprovalsPage />, { persona: 'finance_manager', path: '/app/approvals' })

    const row = await screen.findByTestId(`approvals-row-${GO_LIVE_ID}`)
    expect(within(row).getByText('Go-live')).toBeTruthy()
    expect(within(row).getByText('Nadia Helmy')).toBeTruthy()
    expect(row.querySelector('[data-minor="68813877"]')?.getAttribute('data-currency')).toBe('EGP')
    expect(within(row).getByText('Level 1 of 1')).toBeTruthy()

    fireEvent.click(screen.getByTestId(`approvals-approve-${GO_LIVE_ID}`))
    await waitFor(() => expect(calls.some((call) => call.method === 'POST')).toBe(true))
    const post = calls.find((call) => call.method === 'POST')
    expect(post?.headers['If-Match']).toBe('"1"')
    expect(post?.body).toEqual({ decision: 'APPROVE' })
    await waitFor(() => expect(screen.queryByTestId(`approvals-row-${GO_LIVE_ID}`)).toBeNull())
    expect(screen.getByText('Nothing is waiting for you')).toBeTruthy()
  })

  it('needs a reason to reject and sends it', async () => {
    const user = userEvent.setup()
    const calls = mockApi({
      'GET /api/approval-requests': () => pageOf([goLiveRequest()]),
      'POST /api/approval-requests/7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d001/decisions': () => goLiveRequest({ state: 'REJECTED', version: 2, decidableByMe: false }),
    })
    renderPage(<ApprovalsPage />, { persona: 'finance_manager', path: '/app/approvals' })

    await user.click(await screen.findByTestId(`approvals-reject-${GO_LIVE_ID}`))
    const dialog = await screen.findByTestId('approvals-reject-dialog')
    await user.click(within(dialog).getByTestId('approvals-reject-dialog-submit'))
    expect(await within(dialog).findByText('Give a reason')).toBeTruthy()
    expect(calls.some((call) => call.method === 'POST')).toBe(false)

    await user.type(within(dialog).getByLabelText(/Reason/), 'Opening TB is missing the DTB balance')
    await user.click(within(dialog).getByTestId('approvals-reject-dialog-submit'))
    await waitFor(() => expect(calls.some((call) => call.method === 'POST')).toBe(true))
    const post = calls.find((call) => call.method === 'POST')
    expect(post?.body).toEqual({ decision: 'REJECT', reason: 'Opening TB is missing the DTB balance' })
    expect(post?.headers['If-Match']).toBe('"1"')
    await waitFor(() => expect(screen.queryByTestId('approvals-reject-dialog')).toBeNull())
  })

  it('shows the maker why they cannot decide, and never offers the buttons', async () => {
    mockApi({
      'GET /api/approval-requests': (call) => {
        expect(call.query.get('state')).toBe('PENDING')
        return pageOf([goLiveRequest({ decidableByMe: false })])
      },
    })
    renderPage(<ApprovalsPage />, { persona: 'accountant', path: '/app/approvals?view=pending' })
    const row = await screen.findByTestId(`approvals-row-${GO_LIVE_ID}`)
    expect(within(row).getByText('You requested this')).toBeTruthy()
    expect(screen.queryByTestId(`approvals-approve-${GO_LIVE_ID}`)).toBeNull()
  })

  it('names the permission a second level needs', async () => {
    mockApi({ 'GET /api/approval-requests': () => pageOf([writeOffRequest()]) })
    renderPage(<ApprovalsPage />, { persona: 'finance_manager', path: '/app/approvals?view=pending' })
    const row = await screen.findByTestId(`approvals-row-${WRITE_OFF_ID}`)
    expect(within(row).getByText('Level 2 of 2')).toBeTruthy()
    expect(within(row).getByText('You already decided')).toBeTruthy()
  })

  it('approves the focused row with "a", but not as the second key of the shell\'s "g a"', async () => {
    const calls = mockApi({
      'GET /api/approval-requests': () => pageOf([goLiveRequest()]),
      'POST /api/approval-requests/7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d001/decisions': () => goLiveRequest({ state: 'APPROVED', version: 2 }),
    })
    renderPage(<ApprovalsPage />, { persona: 'finance_manager', path: '/app/approvals' })
    const row = await screen.findByTestId(`approvals-row-${GO_LIVE_ID}`)
    row.focus()
    fireEvent.keyDown(row, { key: 'g' })
    fireEvent.keyDown(row, { key: 'a' })
    await new Promise((resolve) => setTimeout(resolve, 20))
    expect(calls.some((call) => call.method === 'POST')).toBe(false)

    fireEvent.keyDown(row, { key: 'a' })
    await waitFor(() => expect(calls.filter((call) => call.method === 'POST')).toHaveLength(1))
  })

  it('opens the request with Enter and shows its decisions', async () => {
    mockApi({
      'GET /api/approval-requests': () => pageOf([writeOffRequest()]),
      'GET /api/approval-requests/7b0c6a51-3f7e-4c38-9d4e-2a91f0c1d002': () => ({ body: writeOffRequest(), etag: '"2"' }),
    })
    renderPage(<ApprovalsPage />, { persona: 'owner', path: '/app/approvals?view=pending' })
    const row = await screen.findByTestId(`approvals-row-${WRITE_OFF_ID}`)
    row.focus()
    fireEvent.keyDown(row, { key: 'Enter' })
    const drawer = await screen.findByTestId('approvals-detail')
    expect(within(drawer).getByText('Tarek Mansour')).toBeTruthy()
    expect(within(drawer).getByText('approvals:final')).toBeTruthy()
  })

  it('becomes a list of cards on a phone, with the same test ids', async () => {
    const width = window.innerWidth
    Object.defineProperty(window, 'innerWidth', { configurable: true, value: 375 })
    try {
      mockApi({ 'GET /api/approval-requests': () => pageOf([goLiveRequest()]) })
      renderPage(<ApprovalsPage />, { persona: 'finance_manager', path: '/app/approvals' })
      const card = await screen.findByTestId(`approvals-row-${GO_LIVE_ID}`)
      expect(card.tagName).toBe('LI')
      expect(within(card).getByTestId(`approvals-approve-${GO_LIVE_ID}`)).toBeTruthy()
      expect(screen.queryByRole('table')).toBeNull()
    } finally {
      Object.defineProperty(window, 'innerWidth', { configurable: true, value: width })
    }
  })
})

describe('subject links', () => {
  it('lands on the screen that owns the subject', () => {
    expect(subjectLink(goLiveRequest())).toBe('/app/go-live')
    expect(subjectLink(writeOffRequest())).toBe('/app/exceptions')
    expect(subjectLink(goLiveRequest({ subjectType: 'STATEMENT_REVISION', subjectId: 'st-2' }))).toBe('/app/statements/st-2')
    expect(subjectLink(goLiveRequest({ subjectType: 'SPOT_CHECK', payload: { scope: 'FILE', importFileId: 'f-1' } }))).toBe('/app/imports/f-1/map')
    expect(subjectLink(goLiveRequest({ subjectType: 'LUMP_SUM_ALLOCATION', payload: { claimId: 'c-9' } }))).toBe('/app/claims/c-9')
    expect(subjectLink(goLiveRequest({ subjectType: 'ROLE_GRANT' }))).toBe('/app/users')
    expect(subjectLink(goLiveRequest({ subjectType: 'SOMETHING_NEW' }))).toBeNull()
  })
})
