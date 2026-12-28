import { expect, test } from '@playwright/test'

test('skeleton: SPA served by nginx, API reachable, SSE streams unbuffered', async ({ page }) => {
  // The diagnostics page (the landing page now lives at /).
  await page.goto('/dev/skeleton')
  await expect(page.getByTestId('ping')).toContainText('ok')
  const ticks = page.getByTestId('sse-ticks').locator('li')
  // The first tick must arrive well before the stream ends (5 ticks, 400 ms apart): proves no proxy buffering.
  await expect(ticks.first()).toBeVisible({ timeout: 1_500 })
  await expect(ticks).toHaveCount(5, { timeout: 5_000 })
})
