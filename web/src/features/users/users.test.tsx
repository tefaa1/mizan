// @vitest-environment jsdom
import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { mockApi, pageOf, renderPage, SEED_USERS, stubMatchMedia } from '@/features/approvals/testing'
import { type RoleGrant, sortGrants, type User } from '@/features/users/api'
import { UsersPage } from '@/features/users/UsersPage'
import { stubLayout } from '@/test/dom'

const grant = (id: string, userId: string, role: string, state: string, extra: Partial<RoleGrant> = {}): RoleGrant => ({
  id,
  userId,
  role,
  state,
  validFrom: '2026-01-01',
  createdAt: '2026-01-01T08:00:00Z',
  grantedByName: 'Dina Wahba',
  permissions: ['ledger:read'],
  ...extra,
})

const USERS: User[] = [
  { id: SEED_USERS.owner.id, displayName: 'Laila Farouk', title: 'Owner', persona: 'owner', app: 'backoffice', active: true, email: 'owner@sahra.example', grants: [grant('g1', SEED_USERS.owner.id, 'owner', 'ACTIVE')] },
  {
    id: SEED_USERS.auditor.id,
    displayName: 'Hossam Fikry',
    title: 'Auditor',
    persona: 'auditor',
    app: 'backoffice',
    active: true,
    grants: [
      grant('g6', SEED_USERS.auditor.id, 'auditor', 'ACTIVE', { validFrom: '2026-11-01', validTo: '2027-06-30' }),
      grant('g9', SEED_USERS.auditor.id, 'finance_manager', 'PENDING', { approvalRequestId: 'ar-1' }),
      grant('g8', SEED_USERS.auditor.id, 'analyst', 'REVOKED'),
    ],
  },
]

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

describe('users and role grants', () => {
  it('orders grants active, pending, then ended', () => {
    expect(sortGrants(USERS[1].grants ?? []).map((item) => item.state)).toEqual(['ACTIVE', 'PENDING', 'REVOKED'])
  })

  it('lists users with their open grants and the pending state', async () => {
    mockApi({ 'GET /api/users': () => pageOf(USERS) })
    renderPage(<UsersPage />, { path: '/app/users', persona: 'owner' })
    const row = await screen.findByTestId('users-row-auditor')
    expect(within(row).getByTestId('users-grant-g6').getAttribute('data-state')).toBe('ACTIVE')
    expect(within(row).getByTestId('users-grant-g9').textContent).toContain('Finance manager: Pending approval')
    expect(within(row).queryByTestId('users-grant-g8')).toBeNull()
    fireEvent.click(row)
    const drawer = await screen.findByTestId('users-drawer')
    expect(within(drawer).queryByTestId('users-grant-role')).toBeNull()
    expect(within(drawer).queryByTestId('users-revoke-g6')).toBeNull()
    expect(within(drawer).getByTestId('users-grant-approval-g9')).toBeTruthy()
  })

  it('lets the admin grant a role and tells when it waits for approval', async () => {
    const calls = mockApi({
      'GET /api/users': () => pageOf(USERS),
      'POST /api/role-grants': (call) => grant('g10', SEED_USERS.auditor.id, (call.body as { role: string }).role, 'PENDING', { approvalRequestId: 'ar-2' }),
    })
    renderPage(<UsersPage />, { path: '/app/users', persona: 'admin' })
    fireEvent.click(await screen.findByTestId('users-row-auditor'))
    fireEvent.click(await screen.findByTestId('users-grant-role'))
    const dialog = await screen.findByTestId('users-grant-dialog')
    const select = dialog.querySelector('select') as HTMLSelectElement
    fireEvent.change(select, { target: { value: 'treasurer' } })
    fireEvent.click(within(dialog).getByTestId('users-grant-submit'))
    await waitFor(() => expect(calls.some((call) => call.method === 'POST')).toBe(true))
    expect(calls.find((call) => call.method === 'POST')?.body).toEqual({ userId: SEED_USERS.auditor.id, role: 'treasurer' })
  })

  it('revokes a grant with a reason', async () => {
    const calls = mockApi({
      'GET /api/users': () => pageOf(USERS),
      'POST /api/role-grants/g6/revoke': () => grant('g6', SEED_USERS.auditor.id, 'auditor', 'REVOKED'),
    })
    renderPage(<UsersPage />, { path: '/app/users', persona: 'admin' })
    fireEvent.click(await screen.findByTestId('users-row-auditor'))
    fireEvent.click(await screen.findByTestId('users-revoke-g6'))
    const dialog = await screen.findByTestId('users-revoke-dialog')
    fireEvent.change(within(dialog).getByRole('textbox'), { target: { value: 'Engagement ended' } })
    fireEvent.click(within(dialog).getByTestId('users-revoke-dialog-submit'))
    await waitFor(() => expect(calls.some((call) => call.method === 'POST')).toBe(true))
    expect(calls.find((call) => call.method === 'POST')?.body).toEqual({ reason: 'Engagement ended' })
  })
})
