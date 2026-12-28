import { expect, type Page, type Response } from '@playwright/test'
import { api } from './api'
import type { Me } from './contracts'
import { ROUTES } from './routes'
import { PORTAL_PERSONAS, type PersonaKey, type ScenarioKey } from './seed'
import { SHELL } from './selectors'
import { eventually } from './wait'

/** The shell a persona signs in to: the portal shell for portal personas (R2a), else the app shell. */
function shellOf(persona: PersonaKey): string {
  return PORTAL_PERSONAS.includes(persona) ? SHELL.portalShell : SHELL.appShell
}

/** The signed-in session of `page` (`GET /api/auth/me`). */
export function currentSession(page: Page): Promise<Me> {
  return api(page).get<Me>('/api/auth/me')
}

/**
 * The answer of the demo login the page sends. A 403 `csrf_invalid` is skipped: the CSRF cookie is shared with the
 * tour's own API calls, so it can rotate between the web app reading it and the server checking it, and the web app's
 * client then retries once with the refreshed cookie (web/src/lib/api.ts); the retry's answer is the one that counts.
 */
function demoLoginAnswer(page: Page): Promise<Response> {
  return page.waitForResponse(async (response) => {
    if (response.request().method() !== 'POST' || new URL(response.url()).pathname !== '/api/auth/demo-login') return false
    if (response.status() !== 403) return true
    const body = await response.json().catch(() => ({}) as { code?: string })
    return (body as { code?: string }).code !== 'csrf_invalid'
  })
}

/**
 * Claims a fresh sandbox the way a visitor does: landing page, "Open the demo", then the persona's card on the login
 * page. Starts from a signed-out browser context (cookies are cleared first, so an earlier session cannot turn this
 * into a persona switch). Stays on the landing page if the test is already there. Returns the new session.
 */
export async function openDemo(page: Page, persona: PersonaKey, options: { scenario?: ScenarioKey } = {}): Promise<Me> {
  await page.context().clearCookies()
  const onLanding = page.url() !== 'about:blank' && new URL(page.url()).pathname === ROUTES.landing
  if (!onLanding) await page.goto(ROUTES.landing)
  await expect(page.getByTestId(SHELL.landingPage)).toBeVisible()

  // R2: a scenario card of the landing page opens the persona picker for it; "Open the demo" is the going-live default.
  await page.getByTestId(options.scenario ? SHELL.scenario(options.scenario) : SHELL.openDemo).click()
  await expect(page.getByTestId(SHELL.loginPage)).toBeVisible()

  const answer = demoLoginAnswer(page)
  await page.getByTestId(SHELL.persona(persona)).click()
  const response = await answer
  expect(response.status(), `POST /api/auth/demo-login as ${persona}`).toBe(200)

  await expect(page.getByTestId(shellOf(persona))).toBeVisible()
  await expect(page.getByTestId(SHELL.currentPersona)).toHaveAttribute('data-persona', persona)
  const me = await currentSession(page)
  expect(me.user?.persona, 'signed-in persona').toBe(persona)
  expect(me.tenant?.kind, 'the demo runs in a private sandbox').toBe('SANDBOX')
  return me
}

/**
 * Switches persona from the header menu: same sandbox, same screen (pages the role may not open show no-access).
 * Asserts that the tenant did not change. Outside the shell (print views, /proof) it first opens the cockpit.
 */
/** Closes an open drawer or dialog, as a person does before using the header (the overlay covers it). */
export async function closeOverlays(page: Page): Promise<void> {
  const dialog = page.getByRole('dialog').first()
  for (let i = 0; i < 3 && (await dialog.isVisible()); i += 1) {
    await page.keyboard.press('Escape')
    await dialog.waitFor({ state: 'hidden', timeout: 2000 }).catch(() => undefined)
  }
}

export async function switchPersona(page: Page, persona: PersonaKey): Promise<Me> {
  const before = await currentSession(page)
  if (before.user?.persona === persona) return before

  await closeOverlays(page)
  const switcher = page.getByTestId(SHELL.currentPersona)
  if (!(await switcher.isVisible())) {
    await page.goto(ROUTES.cockpit)
    await expect(switcher).toBeVisible()
  }
  // Right after another switch the previous menu is still playing its exit animation; opening it again in that moment
  // is lost, because the exit then unmounts it. Wait until it is gone, as anybody slower than ~150 ms does.
  const menu = page.getByTestId(SHELL.personaMenu)
  await expect(menu).toHaveCount(0)
  await switcher.click()
  await expect(menu).toBeVisible()

  const answer = demoLoginAnswer(page)
  await page.getByTestId(SHELL.switchPersona(persona)).click()
  const response = await answer
  expect(response.status(), `persona switch to ${persona}`).toBe(200)

  await expect(switcher).toHaveAttribute('data-persona', persona)
  // A portal persona lands on /portal; a back-office persona switched from the portal lands on /app.
  if (PORTAL_PERSONAS.includes(persona) !== PORTAL_PERSONAS.includes(before.user?.persona ?? '')) {
    await expect(page.getByTestId(shellOf(persona))).toBeVisible()
  }
  const after = await currentSession(page)
  expect(after.user?.persona, 'persona after the switch').toBe(persona)
  expect(after.tenant?.id, 'switching persona keeps the sandbox').toBe(before.tenant?.id)
  return after
}

/**
 * "Reset demo" from the header: a fresh clone of the seed for the same persona. Asserts that the tenant changed and
 * returns the new session.
 */
export async function resetDemo(page: Page): Promise<Me> {
  const before = await currentSession(page)
  await page.getByTestId(SHELL.resetDemo).click()
  const answer = page.waitForResponse(
    (response) => response.request().method() === 'POST' && new URL(response.url()).pathname === '/api/demo/reset',
  )
  await page.getByTestId(SHELL.resetDemoConfirm).click()
  const response = await answer
  expect(response.status(), 'POST /api/demo/reset').toBe(200)

  const after = await eventually(() => currentSession(page), (me) => !!me.tenant?.id && me.tenant.id !== before.tenant?.id, {
    message: 'the session to move to the new sandbox',
    timeout: 30_000,
  })
  expect(after.tenant?.kind, 'a reset opens a new sandbox').toBe('SANDBOX')
  expect(after.user?.persona, 'a reset keeps the persona').toBe(before.user?.persona)
  await expect(page.getByTestId(SHELL.appShell)).toBeVisible()
  return after
}
