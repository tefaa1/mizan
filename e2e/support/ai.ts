import { expect, test, type BrowserContext, type Page } from '@playwright/test'
import { AI_ADMIN_SELECTOR, AI_CONTROL_SELECTOR } from './selectors'

/** Annotation scripts/lib/tour-matrix.mjs reads: the most AI elements any screen of the tour showed at once. */
const AI_CONTROLS_ANNOTATION = 'ai-controls'
const watched = new WeakSet<BrowserContext>()

/**
 * The AI switch is off (ADR-014): `GET /api/meta/ai` answers exactly `{"mode":"off"}` and the current page renders no
 * AI element. Every tour of the AI-off stack calls this first; from then on every screen the tour visits is watched,
 * and the gate fails if one of them ever renders an AI element. The endpoint is public, so it works signed out.
 */
export async function assertAiOff(page: Page): Promise<void> {
  const response = await page.request.get('/api/meta/ai', { failOnStatusCode: false })
  expect(response.status(), 'GET /api/meta/ai').toBe(200)
  expect(await response.json(), 'GET /api/meta/ai with the AI switch off').toEqual({ mode: 'off' })
  await watchAiElements(page)
  await expectNoAiControls(page)
}

/**
 * No AI element on the current page: neither `data-ai-control` nor `data-ai-admin`. Call again after navigating, e.g.
 * on the mapper, where "Draft with AI" would be.
 */
export async function expectNoAiControls(page: Page): Promise<void> {
  await expect(page.locator(`${AI_CONTROL_SELECTOR}, ${AI_ADMIN_SELECTOR}`), 'AI elements rendered with the AI switch off').toHaveCount(0)
}

/** Records the most AI elements seen at once, on every page of the context, as the test's `ai-controls` annotation. */
async function watchAiElements(page: Page): Promise<void> {
  const context = page.context()
  if (watched.has(context)) return
  watched.add(context)
  const note = { type: AI_CONTROLS_ANNOTATION, description: '0' }
  test.info().annotations.push(note)
  await context.exposeBinding('mizanAiElements', (_source, count: number) => {
    note.description = String(Math.max(Number(note.description), count))
  })
  const selector = `${AI_CONTROL_SELECTOR}, ${AI_ADMIN_SELECTOR}`
  await context.addInitScript(observeAiElements, selector)
  await page.evaluate(observeAiElements, selector)
}

/** Runs in the page. */
function observeAiElements(selector: string): void {
  let most = 0
  const count = () => {
    const now = document.querySelectorAll(selector).length
    if (now <= most) return
    most = now
    void (window as unknown as { mizanAiElements(count: number): Promise<void> }).mizanAiElements(now)
  }
  new MutationObserver(count).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['data-ai-control', 'data-ai-admin'] })
  count()
}
