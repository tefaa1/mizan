import { describe, expect, it } from 'vitest'
import { detectDateOrder, detectNumberFormat, readAmount } from '@/features/intake/detect'
import { NILE_DATA_GRID, NILE_V1_TEMPLATE } from '@/features/intake/fixtures'
import { headerPath, toGridModel } from '@/features/intake/grid-model'
import { bindColumn, buildDsl, initialForm, knownValueMaps, mappingRequest, prefillValueMap, problemsOf, requestSignature, suggestFormats } from '@/features/intake/mapping'
import { overcharges, totalChecks } from '@/features/intake/statement-model'
import { oracleBadge, verdictOf } from '@/features/intake/statuses'

const model = toGridModel(NILE_DATA_GRID)

/** The tour's manual mapping of Nile's new layout (columns B-L, header rows 1-2, summary sheet ملخص). */
function nileForm() {
  let form = initialForm('REMITTANCE', { counterpartyPartyId: 'nile', name: 'Nile Express V2', dataSheet: 'تفاصيل الشحنات' })
  form = { ...form, headerRows: [0, 1] }
  const fields = ['AWB', 'ORDER_NUMBER', 'EVENT_DATE', 'STATUS', 'COD_AMOUNT', 'DELIVERY_FEE', 'COD_FEE', 'RETURN_FEE', 'REFUSAL_FEE', 'VAT', 'NET_AMOUNT'] as const
  fields.forEach((field, index) => {
    form = bindColumn(form, index + 1, field)
  })
  const cells = { STATEMENT_REF: 'B1', PERIOD_START: 'B2', PERIOD_END: 'B3', LINE_COUNT: 'B4', COD_TOTAL: 'B5', FEES_TOTAL: 'B6', VAT_TOTAL: 'B7', NET_TOTAL: 'B8' } as const
  const summary = { ...form.summary }
  for (const [key, ref] of Object.entries(cells)) summary[key as keyof typeof cells] = { ...(summary[key as keyof typeof cells] ?? { source: 'CELL', cell: '', part: 'FIRST', label: '', labelColumn: 'A', valueColumn: 'B', column: 'A', pick: 'FIRST', fileNamePart: 'STEM', value: '' }), source: 'CELL', cell: ref }
  return { ...form, summary, summarySheet: 'ملخص' }
}

describe('grid model of the Nile V2 layout', () => {
  it('turns merged A1 ranges into 0-based regions and reads header paths over two rows', () => {
    expect(model.merges).toContainEqual({ row: 0, col: 1, rowSpan: 1, colSpan: 4 })
    expect(model.colCount).toBe(12)
    expect(headerPath(model, [0, 1], 1)).toEqual(['بيانات الشحنة', 'رقم البوليصة'])
    // F1:F2 spans both header rows: one text, not two.
    expect(headerPath(model, [0, 1], 5)).toEqual(['مبلغ التحصيل'])
  })
})

describe('number and date detection', () => {
  it('reads Arabic-Indic amounts with Arabic separators and parentheses', () => {
    const format = detectNumberFormat(['١٬١٧٦٫٦١', '(٨٥٫٥٠)', '٥٥٫٠٠'])
    expect(format).toEqual({ digits: 'ARABIC_INDIC', decimalSeparator: 'ARABIC', thousandsSeparator: 'ARABIC', sign: 'PARENTHESES' })
    expect(readAmount('(٨٥٫٥٠)', format)).toBe(-8550n)
    expect(readAmount('١٬١٧٦٫٦١', format)).toBe(117661n)
    expect(readAmount('1,176.61', format)).toBeNull()
  })

  it('prefers day-month-year for ambiguous Egyptian dates', () => {
    expect(detectDateOrder(['26/11/2026', '27/11/2026'])).toBe('DMY')
    expect(detectDateOrder(['2026-11-26'])).toBe('YMD')
    expect(detectDateOrder(['05/06/2026'])).toBe('DMY')
  })

  it('suggests the formats from the mapped columns of the grid', () => {
    const suggestion = suggestFormats(nileForm(), model)
    expect(suggestion?.numbers.sign).toBe('PARENTHESES')
    expect(suggestion?.numbers.decimalSeparator).toBe('ARABIC')
    expect(suggestion?.dates).toBe('DMY')
  })
})

describe('the DSL the mapper sends', () => {
  it('builds the Nile V2 document with column letters, two header rows and the summary cells on ملخص', () => {
    const form = { ...nileForm(), numbers: { digits: 'ARABIC_INDIC' as const, decimalSeparator: 'ARABIC' as const, thousandsSeparator: 'ARABIC' as const, sign: 'PARENTHESES' as const } }
    const dsl = buildDsl(form, { format: 'XLSX', model })
    expect(dsl.header).toEqual({ firstRow: 1, rowCount: 2 })
    expect(dsl.data).toEqual({ firstRow: 3, end: 'LAST_ROW' })
    expect(dsl.sheet).toEqual({ name: 'تفاصيل الشحنات' })
    expect(dsl.columns?.[0]).toEqual({ field: 'AWB', column: 'B' })
    expect(dsl.columns?.at(-1)).toEqual({ field: 'NET_AMOUNT', column: 'L' })
    expect(dsl.statement?.STATEMENT_REF).toEqual({ source: 'CELL', sheet: 'ملخص', cell: 'B1' })
    expect(dsl.totals?.NET_TOTAL).toEqual({ source: 'CELL', sheet: 'ملخص', cell: 'B8' })
    expect(dsl.dates).toBe('DMY')
    expect(problemsOf(form, { format: 'XLSX', model, needsCounterparty: true })).toEqual([])
  })

  it('binds by header path when asked, a merged parent counted once', () => {
    const dsl = buildDsl({ ...nileForm(), bindBy: 'HEADER' }, { format: 'XLSX', model })
    expect(dsl.columns?.find((column) => column.field === 'COD_AMOUNT')).toEqual({ field: 'COD_AMOUNT', header: ['مبلغ التحصيل'] })
    expect(dsl.columns?.find((column) => column.field === 'AWB')).toEqual({ field: 'AWB', header: ['بيانات الشحنة', 'رقم البوليصة'] })
  })

  it('lists what is missing before a check', () => {
    const empty = initialForm('REMITTANCE', { name: '' })
    const keys = problemsOf(empty, { format: 'XLSX', model, needsCounterparty: true }).map((problem) => problem.key)
    expect(keys).toEqual(expect.arrayContaining(['name', 'counterparty', 'header', 'columns', 'summary.STATEMENT_REF']))
  })

  it('reuses the status value map of the old layout for the same Arabic texts', () => {
    const known = knownValueMaps([NILE_V1_TEMPLATE])
    const form = prefillValueMap(nileForm(), 'STATUS', ['تم التسليم', 'رفض الاستلام'], known)
    expect(form.valueMaps.STATUS).toEqual({ 'تم التسليم': 'DELIVERED', 'رفض الاستلام': 'RETURNED_REFUSED' })
  })

  it('ignores ids in the signature, so a draft id does not make a check look stale', () => {
    const form = nileForm()
    const context = { format: 'XLSX' as const, model }
    expect(requestSignature(mappingRequest(form, context, null))).toBe(requestSignature(mappingRequest(form, context, 'draft-1')))
  })
})

describe('statuses and statement helpers', () => {
  it('names the oracle badge the tour reads', () => {
    expect(oracleBadge('PUBLISHED', 'SUMMARY_TOTALS')).toEqual({ tone: 'positive', label: 'Summary totals match' })
    expect(oracleBadge('REJECTED', 'SUMMARY_TOTALS', 'ORACLE_FAILED')?.tone).toBe('negative')
    expect(verdictOf({ outcome: 'VERIFIED' })).toBe('PASSED')
    expect(verdictOf({ outcome: 'REJECTED' })).toBe('FAILED')
  })

  it('finds overcharged fees and compares declared with computed totals', () => {
    const found = overcharges([{ awb: 'NE1', fees: { DELIVERY: { chargedMinor: 5500, expectedMinor: 4000 }, COD_COLLECTION: { chargedMinor: 938, expectedMinor: 938 }, RETURN: { chargedMinor: 100 } } }])
    expect(found.map((fee) => [fee.feeType, fee.expected, fee.charged])).toEqual([['DELIVERY', 4000, 5500]])
    expect(totalChecks({ NET_TOTAL: 10 }, { NET_TOTAL: 11, LINE_COUNT: 2 })).toEqual([
      { total: 'NET_TOTAL', declared: 10, computed: 11, matches: false },
      { total: 'LINE_COUNT', declared: undefined, computed: 2, matches: true },
    ])
  })
})
