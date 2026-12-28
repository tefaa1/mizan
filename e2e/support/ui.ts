import { expect, type Locator, type Page } from '@playwright/test'
import { DEFAULT_CURRENCY, type ParsedMoney } from './money'

/**
 * Reading what the UI shows, from the machine attributes the kit renders for tests (SPEC 7): `<Money>` carries the
 * exact amount in `data-minor` and `data-currency` (its visible digits and its screen-reader sentence are never parsed),
 * and `<StatusChip>` carries the API code in `data-state`. A locator may point at the kit element itself or at an
 * element holding one (a tile, a cell, a row); the first such element inside it is read.
 */

type RawMoney = { found: boolean; minor: string | null; currency: string | null }

/** The amount shown by `locator`: a `<Money>` element, or an element (a tile, a cell) holding one. */
export async function readMoney(locator: Locator): Promise<ParsedMoney> {
  const raw = await locator.evaluate((root): RawMoney => {
    const money = root.matches('[data-minor]') ? root : root.querySelector('[data-minor]')
    return money
      ? { found: true, minor: money.getAttribute('data-minor'), currency: money.getAttribute('data-currency') }
      : { found: false, minor: null, currency: null }
  })
  if (!raw.found) throw new Error('No <Money> here: neither the element nor its content carries data-minor')
  if (raw.minor === null || !/^-?\d+$/.test(raw.minor)) throw new Error(`data-minor is not an integer: ${raw.minor}`)
  if (!raw.currency) throw new Error('data-minor without data-currency')
  const minor = Number(raw.minor)
  if (!Number.isSafeInteger(minor)) throw new RangeError(`data-minor out of range: ${raw.minor}`)
  return { minor, currency: raw.currency }
}

/** Waits until `locator` shows `expectedMinor` (SSE-driven screens update a moment after the API). */
export async function expectMoney(
  locator: Locator,
  expectedMinor: number,
  options: { currency?: string; message?: string; timeout?: number } = {},
): Promise<void> {
  const currency = options.currency ?? DEFAULT_CURRENCY
  await expect
    .poll(async () => {
      try {
        const value = await readMoney(locator)
        return `${value.currency} ${value.minor}`
      } catch (error) {
        return error instanceof Error ? error.message : String(error)
      }
    }, { message: options.message ?? 'amount shown', timeout: options.timeout })
    .toBe(`${currency} ${expectedMinor}`)
}

/** The API code shown by `locator`: its own `data-state`, else that of the first element inside it carrying one. */
export async function readState(locator: Locator): Promise<string> {
  const state = await locator.evaluate((root) => {
    const chip = root.matches('[data-state]') ? root : root.querySelector('[data-state]')
    return chip ? chip.getAttribute('data-state') : null
  })
  if (state === null) throw new Error('No status here: neither the element nor its content carries data-state')
  return state
}

/** Waits until the status chip at `locator` (or the first one inside it) shows the API code `state`. */
export async function expectState(locator: Locator, state: string, options: { message?: string; timeout?: number } = {}): Promise<void> {
  await expect
    .poll(async () => {
      try {
        return await readState(locator)
      } catch (error) {
        return error instanceof Error ? error.message : String(error)
      }
    }, { message: options.message ?? `state ${state}`, timeout: options.timeout })
    .toBe(state)
}

/**
 * Clicks a link or button that may open a new tab (print views, evidence packs) and returns the page that shows the
 * result: the new tab if one opened, else the same page after navigation.
 */
export async function clickAndFollow(page: Page, locator: Locator): Promise<Page> {
  const popup = page.context().waitForEvent('page', { timeout: 5_000 }).catch(() => undefined)
  await locator.click()
  const opened = await popup
  if (opened) {
    await opened.waitForLoadState()
    return opened
  }
  await page.waitForLoadState()
  return page
}
