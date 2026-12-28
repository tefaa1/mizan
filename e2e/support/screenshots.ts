import type { Page } from '@playwright/test'

/**
 * Release screenshots (README, docs/screenshots/): off unless MIZAN_SCREENSHOTS names an output folder. Shots are
 * taken at 1440x900 after the step's own assertions passed, so they never change what a tour checks.
 */
const SHOTS = process.env.MIZAN_SCREENSHOTS

export async function shot(page: Page, name: string, scrollTo?: string): Promise<void> {
  if (!SHOTS) return
  await page.setViewportSize({ width: 1440, height: 900 })
  if (scrollTo) await page.getByTestId(scrollTo).scrollIntoViewIfNeeded()
  else await page.evaluate(() => window.scrollTo(0, 0))
  await page.waitForTimeout(800)
  await page.screenshot({ path: `${SHOTS}/${name}.png` })
}
