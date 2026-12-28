import { expect, type Page } from '@playwright/test'
import { responseOf } from './api'
import type { TemplateMapping } from './contracts'
import { qualifier } from './r2'

// The template mapper (screen 8) by hand: used by the R1 tour and by the R3 tour's AI-off run, which must reach the same
// template as the AI draft. Test ids: web/src/features/intake/TESTIDS.md.

export type Choice = { readonly value: string; readonly label: string | RegExp }

/**
 * The manual mapping of Nile's new layout (generator.md 3.3, sheet "تفاصيل الشحنات"): two merged header rows,
 * Arabic-Indic digits with Arabic separators, negatives in parentheses, dd/MM/yyyy text dates, totals on the summary
 * sheet "ملخص" (labels A1-A8, values B1-B8). Values are the template DSL's (intake.md 6.8, `TemplateColumnBinding.field`,
 * `TemplateNumberFormat`, `dates`, statement and totals keys); the option labels match intake TESTIDS.md.
 */
const NILE_V2_MAPPING = {
  /** Grid rows are counted from 0: rows 1-2 of the sheet. */
  headerRows: [0, 1],
  columns: [
    { column: 'B', field: { value: 'AWB', label: /AWB/i } },
    { column: 'C', field: { value: 'ORDER_NUMBER', label: /order number/i } },
    { column: 'D', field: { value: 'EVENT_DATE', label: /date/i } },
    { column: 'E', field: { value: 'STATUS', label: /status/i } },
    { column: 'F', field: { value: 'COD_AMOUNT', label: /COD amount/i } },
    { column: 'G', field: { value: 'DELIVERY_FEE', label: /delivery fee/i } },
    { column: 'H', field: { value: 'COD_FEE', label: /COD fee/i } },
    { column: 'I', field: { value: 'RETURN_FEE', label: /return fee/i } },
    { column: 'J', field: { value: 'REFUSAL_FEE', label: /refusal fee/i } },
    { column: 'K', field: { value: 'VAT', label: /VAT/i } },
    { column: 'L', field: { value: 'NET_AMOUNT', label: /net/i } },
  ],
  dateFormat: { value: 'DMY', label: /dd\/MM\/yyyy|day.*month.*year/i },
  digitSet: { value: 'ARABIC_INDIC', label: /Arabic-Indic/i },
  signConvention: { value: 'PARENTHESES', label: /parenthes/i },
  summarySheet: { value: 'ملخص', label: 'ملخص' },
  /** `statement` and `totals` keys of the DSL, each read from one cell of the summary sheet. */
  summaryCells: {
    STATEMENT_REF: 'B1',
    PERIOD_START: 'B2',
    PERIOD_END: 'B3',
    LINE_COUNT: 'B4',
    COD_TOTAL: 'B5',
    FEES_TOTAL: 'B6',
    VAT_TOTAL: 'B7',
    NET_TOTAL: 'B8',
  },
} as const satisfies {
  headerRows: readonly number[]
  columns: readonly { column: string; field: Choice }[]
  dateFormat: Choice
  digitSet: Choice
  signConvention: Choice
  summarySheet: Choice
  summaryCells: Record<string, string>
}

/** A native <select> or a listbox-style select (trigger, then option by accessible name). */
export async function choose(page: Page, testId: string, choice: Choice): Promise<void> {
  const control = page.getByTestId(testId)
  if (await control.evaluate((element) => element instanceof HTMLSelectElement)) {
    await control.selectOption(choice.value)
    return
  }
  await control.click()
  const option = typeof choice.label === 'string'
    ? page.getByRole('option', { name: choice.label, exact: true })
    : page.getByRole('option', { name: choice.label })
  await option.click()
}

function columnIndex(letter: string): number {
  return letter.toUpperCase().split('').reduce((index, char) => index * 26 + (char.charCodeAt(0) - 64), 0) - 1
}

/**
 * Maps Nile's new layout on the open mapper of `fileId` and checks it against the file; returns that check's answer
 * (the saved DRAFT and its preview).
 */
export async function mapNileHardLayout(page: Page, fileId: string): Promise<TemplateMapping> {
  const grid = page.getByTestId('mapper-grid')
  for (const row of NILE_V2_MAPPING.headerRows) await grid.locator(`[data-pos="${row}:-1"]`).click()
  for (const { column, field } of NILE_V2_MAPPING.columns) {
    const header = grid.locator(`[data-pos="-1:${columnIndex(column)}"]`)
    await header.click()
    await choose(page, 'mapper-field', field)
    await expect(header).toHaveAttribute('data-mapped', 'true')
  }
  await choose(page, 'mapper-date-format', NILE_V2_MAPPING.dateFormat)
  await choose(page, 'mapper-digit-set', NILE_V2_MAPPING.digitSet)
  await choose(page, 'mapper-sign-convention', NILE_V2_MAPPING.signConvention)
  await choose(page, 'mapper-summary-sheet', NILE_V2_MAPPING.summarySheet)
  for (const [key, cell] of Object.entries(NILE_V2_MAPPING.summaryCells)) {
    await page.getByTestId(`mapper-summary-${qualifier(key)}`).fill(cell)
  }

  const mapping = await responseOf<TemplateMapping>(page, 'POST', `/api/import-files/${fileId}/mapping`, () =>
    page.getByTestId('mapper-check').click(),
  )
  return mapping.data
}
