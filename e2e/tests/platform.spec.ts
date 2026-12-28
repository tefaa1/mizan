import { expect, type Page, test } from '@playwright/test'

/**
 * The platform foundation end to end, through the production images (nginx -> Spring Boot -> Postgres with RLS):
 * one-click persona login into a private sandbox, permissions, the audit trail, a persona switch that keeps the
 * sandbox, Reset demo (a fresh clone of the seed), sign out, and the portal personas that arrive in R2a.
 *
 * Each test starts with a fresh browser context, i.e. without a session. Each login without a session and each reset
 * creates a sandbox, which the API limits to 10 per client IP per hour: this file creates 2 per run.
 */

type Me = {
  // 'backoffice' | 'portal' per SPEC; 'web' | 'mobile' from the API before the R1 platform change.
  user: { id: string; displayName: string; persona: string; app: 'backoffice' | 'portal' | 'web' | 'mobile' }
  tenant: { id: string; name: string; kind: string }
  permissions: string[]
}

/** The session as the API sees it; page.request shares the browser context's cookies. */
async function me(page: Page): Promise<Me> {
  const response = await page.request.get('/api/auth/me')
  expect(response.status(), 'GET /api/auth/me').toBe(200)
  return (await response.json()) as Me
}

function auditRows(page: Page, action: string) {
  return page.getByTestId('audit-table').getByRole('row').filter({ hasText: action })
}

test('back office: persona login, audit trail, persona switch, reset demo, sign out', async ({ page }) => {
  const persona = page.getByTestId('current-persona')

  await test.step('landing page opens the demo', async () => {
    await page.goto('/')
    await expect(page.getByTestId('landing-page')).toBeVisible()
    await expect(page.getByRole('heading', { level: 1, name: 'Mizan' })).toBeVisible()
    await page.getByTestId('landing-open-demo').click()
    await expect(page).toHaveURL(/\/login$/)
  })

  await test.step('analyst persona signs in to a new sandbox', async () => {
    await expect(page.getByTestId('persona-group-backoffice')).toBeVisible()
    await page.getByTestId('persona-analyst').click()

    await expect(page).toHaveURL(/\/app$/)
    await expect(page.getByTestId('app-shell')).toBeVisible()
    await expect(persona).toHaveAttribute('data-persona', 'analyst')
    await expect(persona).toContainText('Amir Saleh')
    await expect(page.getByTestId('tenant-badge')).toContainText('Sandbox')
    await expect(page.getByTestId('tenant-badge')).toContainText('Sahra Botanicals (fictional)')
    // The shell's event stream (SSE through nginx, authenticated by the session cookie) is live.
    await expect(page.getByTestId('live-status')).toHaveAttribute('data-status', 'open')
  })

  const sandbox = (await me(page)).tenant
  expect(sandbox.kind).toBe('SANDBOX')

  await test.step('the analyst may not read the audit trail', async () => {
    // audit:read belongs to the owner, finance manager, accountant, auditor and admin: no link, and the page says so.
    await expect(page.getByTestId('nav-cockpit')).toBeVisible()
    await expect(page.getByTestId('nav-audit')).toHaveCount(0)
    await page.goto('/app/audit')
    await expect(page.getByTestId('no-access')).toBeVisible()
  })

  await test.step('switching to the owner keeps the sandbox and opens the audit trail', async () => {
    await persona.click()
    await page.getByTestId('switch-persona-owner').click()

    await expect(persona).toHaveAttribute('data-persona', 'owner')
    await expect(persona).toContainText('Laila Farouk')
    await expect(page).toHaveURL(/\/app\/audit$/)
    expect((await me(page)).tenant.id).toBe(sandbox.id)

    // The same page, now with the owner's permissions: Amir's login and the persona switch, newest first.
    await expect(page.getByTestId('no-access')).toHaveCount(0)
    await expect(auditRows(page, 'auth.login')).toHaveCount(1)
    await expect(auditRows(page, 'auth.login')).toContainText('Amir Saleh')
    await expect(auditRows(page, 'auth.persona_switch')).toContainText('Laila Farouk')
    await expect(page.getByTestId('nav-audit')).toBeVisible()
  })

  await test.step('reset demo replaces the sandbox with a fresh copy of the seed', async () => {
    await page.getByTestId('reset-demo').click()
    await page.getByTestId('reset-demo-confirm').click()

    await expect(page).toHaveURL(/\/app$/)
    await expect(page.getByTestId('app-shell')).toBeVisible()
    await expect(persona).toHaveAttribute('data-persona', 'owner')
    const fresh = await me(page)
    expect(fresh.tenant.kind).toBe('SANDBOX')
    expect(fresh.tenant.id).not.toBe(sandbox.id)
    await expect(page.getByTestId('live-status')).toHaveAttribute('data-status', 'open')

    // The new sandbox starts from the seed: its trail holds the reset only.
    await page.getByTestId('nav-audit').click()
    await expect(page).toHaveURL(/\/app\/audit$/)
    await expect(auditRows(page, 'demo.reset')).toHaveCount(1)
    await expect(auditRows(page, 'demo.reset')).toContainText('Laila Farouk')
    await expect(auditRows(page, 'auth.login')).toHaveCount(0)
  })

  await test.step('sign out returns to the persona page', async () => {
    await page.getByTestId('user-menu').click()
    await page.getByTestId('logout').click()

    await expect(page).toHaveURL(/\/login$/)
    await expect(page.getByTestId('login-page')).toBeVisible()
    await expect(page.getByTestId('persona-owner')).toBeVisible()
    await expect(page.getByTestId('login-current-session')).toHaveCount(0)
    expect((await page.request.get('/api/auth/me')).status()).toBe(401)
  })
})

test('portal personas sign in to the portal shell (R2a)', async ({ page }) => {
  await page.goto('/login')
  await expect(page.getByTestId('persona-group-portal')).toBeVisible()
  const employee = page.getByTestId('persona-employee')
  await expect(employee).toBeVisible()
  await expect(employee).toHaveAttribute('data-available', 'true')
  await expect(employee).toContainText('Youssef Kamel')
  expect((await page.request.get('/api/auth/me')).status()).toBe(401)

  // the old field-app URL leads to /portal, which needs a portal session
  await employee.click()
  await expect(page.getByTestId('portal-shell')).toBeVisible()
  await page.goto('/m')
  await expect(page).toHaveURL(/\/portal/)
  await expect(page.getByTestId('portal-shell')).toBeVisible()
})
