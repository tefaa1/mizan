import { AxeBuilder } from '@axe-core/playwright'
import { expect, test, type Page } from '@playwright/test'

/** WCAG 2.2 AA (SPEC 7), as axe tags. */
export const AXE_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'] as const

/** Impacts that fail the check; minor and moderate findings are attached to the report only. */
export const BLOCKING_IMPACTS: readonly string[] = ['serious', 'critical']

type AxeResults = Awaited<ReturnType<AxeBuilder['analyze']>>
export type AxeViolation = AxeResults['violations'][number]

export type AxeCheckOptions = {
  /** CSS selectors to limit the scan to. */
  include?: readonly string[]
  /** CSS selectors to leave out (e.g. a third-party embed). Record why next to the call. */
  exclude?: readonly string[]
  /** axe rule ids to skip. Record why next to the call. */
  disableRules?: readonly string[]
  /**
   * `true` (default): a failure is a soft assertion, so the tour carries on and still fails at the end with every
   * screen's findings. `false`: stop here.
   */
  soft?: boolean
}

/** Waits for running transitions (a toast or drawer fading in has a momentary low contrast); endless ones do not count. */
async function settleAnimations(page: Page): Promise<void> {
  await page.evaluate(() =>
    Promise.race([
      Promise.all(
        document
          .getAnimations()
          .filter((animation) => animation.effect?.getComputedTiming().endTime !== Infinity)
          .map((animation) => animation.finished.catch(() => undefined)),
      ),
      new Promise((resolve) => setTimeout(resolve, 2_000)),
    ]).then(() => undefined),
  )
}

/**
 * Runs axe on the current page and fails on serious or critical violations of WCAG 2.2 AA. Every violation (any
 * impact) is attached to the test report as `axe-<name>.json`. Returns the blocking violations.
 * SPEC 7 requires it on the cockpit, workbench, mapper and approvals.
 */
export async function axeCheck(page: Page, name: string, options: AxeCheckOptions = {}): Promise<AxeViolation[]> {
  let builder = new AxeBuilder({ page }).withTags([...AXE_TAGS])
  for (const selector of options.include ?? []) builder = builder.include(selector)
  for (const selector of options.exclude ?? []) builder = builder.exclude(selector)
  if (options.disableRules?.length) builder = builder.disableRules([...options.disableRules])
  await settleAnimations(page)
  const results = await builder.analyze()

  await test.info().attach(`axe-${name}.json`, {
    body: JSON.stringify({ url: results.url, violations: results.violations }, null, 2),
    contentType: 'application/json',
  })

  const blocking = results.violations.filter((violation) => BLOCKING_IMPACTS.includes(violation.impact ?? ''))
  const summary = blocking.map((violation) => {
    const targets = violation.nodes.slice(0, 3).map((node) => node.target.join(' ')).join(' | ')
    return `${violation.id} (${violation.impact}): ${violation.help}; ${violation.nodes.length} node(s), e.g. ${targets}`
  })
  const assert = options.soft === false ? expect : expect.soft
  assert(summary, `axe on ${name}: serious or critical WCAG 2.2 AA violations`).toEqual([])
  return blocking
}
