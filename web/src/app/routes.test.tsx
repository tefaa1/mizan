// @vitest-environment jsdom
import { cleanup, render, screen } from '@testing-library/react'
import { createMemoryRouter, Outlet, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it } from 'vitest'
import type { FeatureRoute } from '@/app/feature'
import { toRouteObject } from '@/app/routes'
import { createSession, SessionContext } from '@/features/auth/session'
import type { Me } from '@/features/auth/types'
import { PERSONA_PERMISSIONS } from '@/test/personas'

afterEach(cleanup)

const page = (text: string): FeatureRoute['page'] => async () => () => <p>{text}</p>

const ROUTES: FeatureRoute[] = [
  { index: true, permission: 'reports:read', page: page('Cockpit') },
  { path: 'audit', permission: 'audit:read', page: page('Audit log') },
  { path: 'settings', permission: 'admin:settings', page: page('Settings') },
  { path: 'users', permission: ['admin:users', 'grants:approve'], page: page('Users') },
  { path: 'kit', page: page('UI kit') },
]

function sessionOf(persona: string): Me {
  return {
    user: { id: `user-${persona}`, displayName: persona === 'analyst' ? 'Amir Saleh' : 'Someone', title: 'Role', persona, app: 'backoffice', locale: 'en' },
    tenant: { id: 'tenant-1', name: 'Sahra Botanicals (fictional)', kind: 'SANDBOX', createdAt: '2026-12-02T08:00:00Z' },
    permissions: [...PERSONA_PERMISSIONS[persona]],
    personas: [],
  }
}

function renderAt(path: string, persona: string) {
  const session = createSession(sessionOf(persona))
  const router = createMemoryRouter(
    [
      {
        path: '/app',
        element: (
          <SessionContext value={session}>
            <Outlet />
          </SessionContext>
        ),
        children: ROUTES.map(toRouteObject),
      },
    ],
    { initialEntries: [path] },
  )
  render(<RouterProvider router={router} />)
  return router
}

describe('route permission gate', () => {
  it('renders the page when the persona holds the permission', async () => {
    renderAt('/app/audit', 'owner')
    expect(await screen.findByText('Audit log')).toBeTruthy()
    expect(screen.queryByTestId('no-access')).toBeNull()
  })

  it('shows "not part of your role" with the missing permission otherwise', async () => {
    renderAt('/app/audit', 'analyst')
    const panel = await screen.findByTestId('no-access')
    expect(panel.textContent).toContain('audit:read')
    expect(panel.textContent).toContain('Amir Saleh')
    expect(screen.queryByText('Audit log')).toBeNull()
  })

  it('accepts any permission of a list', async () => {
    renderAt('/app/users', 'owner')
    expect(await screen.findByText('Users')).toBeTruthy()
    cleanup()
    renderAt('/app/users', 'analyst')
    expect((await screen.findByTestId('no-access')).textContent).toContain('admin:users or grants:approve')
  })

  it('sends a persona without the cockpit from /app to its own first page', async () => {
    const router = renderAt('/app', 'admin')
    expect(await screen.findByText('Settings')).toBeTruthy()
    expect(router.state.location.pathname).toBe('/app/settings')
  })

  it('leaves routes without a rule open to every persona', async () => {
    renderAt('/app/kit', 'admin')
    expect(await screen.findByText('UI kit')).toBeTruthy()
  })
})
