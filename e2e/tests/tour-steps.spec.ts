import { readFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import { expect, test } from '@playwright/test'
import { R1_STEPS } from '../support/r1-steps'
import { R2A_STEPS, R2B_STEPS, R2C_STEPS } from '../support/r2-steps'
import { R3_STEPS } from '../support/r3-steps'

// The tours' test.step titles are PRODUCT's acceptance-tour text (PRODUCT 11), verbatim without the bold markers.
// No browser and no stack: these tests read docs/PRODUCT.md.

const PRODUCT_MD = fileURLToPath(new URL('../../docs/PRODUCT.md', import.meta.url))

/**
 * The numbered lines right under PRODUCT's "**Acceptance tour: `<spec>`**" line, bold markers removed. R3 groups them
 * under "- *Mock run:*" and "- *Off run:*", which are skipped.
 */
function acceptanceTour(markdown: string, spec: string): string[] {
  const lines = markdown.split(/\r?\n/)
  const heading = lines.findIndex((line) => line.trim() === `**Acceptance tour: \`${spec}\`**`)
  if (heading < 0) throw new Error(`docs/PRODUCT.md has no acceptance tour for ${spec}`)
  const steps: string[] = []
  for (const line of lines.slice(heading + 1)) {
    if (/^- \*(Mock|Off) run:\*$/.test(line)) continue
    if (!/^\s*\d+\. /.test(line)) break
    steps.push(line.replace(/\*\*/g, '').trim())
  }
  return steps
}

test.describe('tour step titles', () => {
  test("the R1 tour's steps are PRODUCT's acceptance tour, verbatim", async () => {
    const product = acceptanceTour(await readFile(PRODUCT_MD, 'utf8'), 'e2e/tours/r1-cod-order-to-cash.spec.ts')
    expect(product).toHaveLength(15)
    expect([...R1_STEPS]).toEqual(product)
  })

  const later: [string, readonly string[]][] = [
    ['e2e/tours/r2a-pay-and-spend.spec.ts', R2A_STEPS],
    ['e2e/tours/r2b-tax-and-close.spec.ts', R2B_STEPS],
    ['e2e/tours/r2c-cash-and-margin.spec.ts', R2C_STEPS],
    ['e2e/tours/r3-smart-features-and-proof.spec.ts', R3_STEPS],
  ]
  for (const [spec, steps] of later) {
    test(`the steps of ${spec} are PRODUCT's acceptance tour, verbatim`, async () => {
      const product = acceptanceTour(await readFile(PRODUCT_MD, 'utf8'), spec)
      expect(product.length).toBeGreaterThan(0)
      expect([...steps]).toEqual(product)
    })
  }
})
